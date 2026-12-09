/**
 * ============================================================================
 * 读链路压测（k6）
 * ============================================================================
 *
 * 测什么：
 *   GET /api/movie/list          影片列表
 *   GET /api/schedule/list       某部影片的场次列表
 *   GET /api/schedule/{id}       场次详情（注意：这条会被 Sentinel 热点规则限流）
 *   GET /api/seat/map/{id}       座位图（纯查库，没有缓存）
 *
 * 怎么跑：
 *   k6 run loadtest/read.js
 *   k6 run -e TARGET_VUS=100 loadtest/read.js          # 目标 100 并发
 *   k6 run -e BASE=http://127.0.0.1:8080 loadtest/read.js
 *
 * 结果怎么看：
 *   - http_req_duration......请求耗时，p(95)/p(99) 是重点
 *   - business_ok............业务成功的比例（body 里 code === 200）
 *   - checks.................断言通过率
 *   - http_req_failed........HTTP 层失败（网络错误、5xx、Sentinel 429）
 *
 * 为什么除了 http_req_failed 还要看 business_ok：
 *   本项目的 GlobalExceptionHandler 把业务异常也返回 HTTP 200，只在 body 里
 *   写 code != 200。所以被限流/业务拒绝的请求不会计入 http_req_failed，
 *   只看它会把「压测早就被挡住了」误判成「一切正常」。
 * ============================================================================
 */

import http from 'k6/http';
import { check, sleep } from 'k6';
import { Rate } from 'k6/metrics';

// BASE 可以通过环境变量覆盖，默认走网关。
// 注意容器模式下网关只绑定 127.0.0.1:8080，k6 必须跑在宿主机上。
const BASE = __ENV.BASE || 'http://127.0.0.1:8080';

// 目标并发。ramping-vus 会从 0 逐步升上来，避免一上来就打满把冷启动数据混进来。
const TARGET_VUS = Number(__ENV.TARGET_VUS || 50);

// 自定义业务成功率指标：只认 body.code === 200。
const businessOk = new Rate('business_ok');

export const options = {
  scenarios: {
    // 场景名会出现在结果里，方便对比不同场景。
    read: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        // 30 秒爬到目标并发：这个阶段可以观察 RT 随 VU 上升的曲线
        { duration: '30s', target: TARGET_VUS },
        // 保持 2 分钟稳态：取这 2 分钟的数据作为有效结果
        { duration: '2m', target: TARGET_VUS },
        // 30 秒降下来，让在途请求自然结束
        { duration: '30s', target: 0 },
      ],
      // 降并发时最多等 10 秒让请求结束，超时的 VU 会被强制中断
      gracefulRampDown: '10s',
    },
  },

  // 阈值：不满足时 k6 退出码非 0，CI 里可以直接当门禁。
  thresholds: {
    // 断言通过率 99% 以上
    checks: ['rate>0.99'],
    // 业务成功率 99% 以上
    business_ok: ['rate>0.99'],
    // 全站读请求：p95 300ms、p99 800ms
    http_req_duration: ['p(95)<300', 'p(99)<800'],
    // 按 tag 拆开看单个接口
    'http_req_duration{name:movieList}': ['p(95)<150'],
    'http_req_duration{name:scheduleList}': ['p(95)<200'],
    'http_req_duration{name:scheduleDetail}': ['p(95)<200'],
    'http_req_duration{name:seatMap}': ['p(95)<200'],
  },
};

/**
 * setup() 在整个测试里只执行一次，返回值会作为参数传给每个 VU 的 default()。
 * `vus` 指的是并发用户
 * 这里不做硬编码场次 ID，而是先查影片、再查每部影片的场次，动态得到场次列表。
 * 好处：执行 loadtest/seed-loadtest.sql 扩容场次后，不用改脚本。
 */
export function setup() {
  const moviesRes = http.get(`${BASE}/api/movie/list`, { tags: { name: 'movieList' } });
  const moviesJson = safeJson(moviesRes);
  if (!moviesJson || moviesJson.code !== 200 || !Array.isArray(moviesJson.data)) {
    throw new Error(`获取影片列表失败，检查网关和服务是否已启动。HTTP ${moviesRes.status} body=${moviesRes.body}`);
  }

  const movieIds = [];
  const scheduleIds = [];

  for (const movie of moviesJson.data) {
    movieIds.push(movie.id);
    const res = http.get(`${BASE}/api/schedule/list?movieId=${movie.id}`, {
      tags: { name: 'scheduleList' },
    });
    const j = safeJson(res);
    if (j && j.code === 200 && Array.isArray(j.data)) {
      for (const s of j.data) {
        scheduleIds.push(s.id);
      }
    }
  }

  if (scheduleIds.length === 0) {
    throw new Error('没有发现任何场次。先执行 docker/init-sql/07-seed-data.sql 或 loadtest/seed-loadtest.sql');
  }

  console.log(`[setup] 发现 ${movieIds.length} 部影片、${scheduleIds.length} 个场次`);
  return { movieIds, scheduleIds };
}

/**
 * 每个 VU 每轮迭代执行一次。
 *
 * data 就是 setup() 的返回值。
 * __VU 是当前虚拟用户编号（从 1 开始），__ITER 是当前 VU 的第几次迭代（从 0 开始）。
 * 用它们给不同 VU 分配不同的参数，别让所有请求都打同一个场次。
 */
export default function (data) {
  // 随机选一部影片和一场，避免热点集中在同一个 ID 上。
  // 这里用取模而不是 Math.random，是为了结果可复现：同样的 VU/ITER 一定打同样的接口。
  const movieId = data.movieIds[__ITER % data.movieIds.length];
  const scheduleId = data.scheduleIds[(__VU + __ITER) % data.scheduleIds.length];

  // ---------- 1. 影片列表 ----------
  const movieList = http.get(`${BASE}/api/movie/list`, { tags: { name: 'movieList' } });
  checkAndCount(movieList, 'movie list');

  // ---------- 2. 场次列表 ----------
  const scheduleList = http.get(`${BASE}/api/schedule/list?movieId=${movieId}`, {
    tags: { name: 'scheduleList' },
  });
  checkAndCount(scheduleList, 'schedule list');

  // ---------- 3. 场次详情 ----------
  // ⚠ 这个接口在 ScheduleService.getDetail() 上挂了 @SentinelResource("scheduleDetail")，
  //   Nacos 里的热点参数规则默认是「同一个 scheduleId 5 QPS」。
  //   压测前请执行 loadtest/prepare.sh --raise-sentinel，否则会看到大量
  //   business_ok 掉到 0.2 以下，这不是服务性能问题，是被限流了。
  const scheduleDetail = http.get(`${BASE}/api/schedule/${scheduleId}`, {
    tags: { name: 'scheduleDetail' },
  });
  checkAndCount(scheduleDetail, 'schedule detail');

  // ---------- 4. 座位图 ----------
  const seatMap = http.get(`${BASE}/api/seat/map/${scheduleId}`, { tags: { name: 'seatMap' } });
  checkAndCount(seatMap, 'seat map');

  // 模拟用户思考时间。不加 sleep 的话 VU 会以机器极限发请求，
  // 测出来的是「单机极限 QPS」，不是真实用户行为。
  sleep(0.1 + Math.random() * 0.4);
}

// ---------------------------------------------------------------------------
// 工具函数
// ---------------------------------------------------------------------------

/**
 * k6 没有内置的「安全 JSON 解析」：body 不是合法 JSON 时 r.json() 会抛异常，
 * 直接把整个迭代打断。这里统一包一层，解析失败返回 null。
 */
function safeJson(res) {
  try {
    return res.json();
  } catch (e) {
    return null;
  }
}

/**
 * 同时做两件事：
 * 1. check() 记一个断言（会进入 checks 指标）；
 * 2. 把业务是否成功写入 business_ok 指标。
 *
 * 注意 HTTP 200 不代表业务成功，必须看 body.code。
 */
function checkAndCount(res, label) {
  const body = safeJson(res);
  const ok = res.status === 200 && body && body.code === 200;
  businessOk.add(ok);
  check(res, {
    [`${label} 业务成功`]: () => !!ok,
    [`${label} HTTP 200`]: (r) => r.status === 200,
  });
  return ok;
}
