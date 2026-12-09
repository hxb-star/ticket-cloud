/**
 * ============================================================================
 * 下单 → 取消 闭环压测（k6）
 * ============================================================================
 *
 * 为什么是「下单 → 取消」而不是「下单 → 支付」：
 *   座位是有限资源。下单成功后座位被锁 15 分钟，支付成功后座位永久售出。
 *   如果只压「下单」，几十个 VU 几秒钟就把 384 个座位打光，之后的请求全是
 *   业务失败，压测只能跑十几秒。
 *   取消订单会同步释放 Redis 占位和数据库座位，所以「下单 → 取消」可以无限循环，
 *   才能跑出稳定、可持续的写链路 QPS。
 *
 * 这条链路覆盖了什么：
 *   网关鉴权 → order-service → Seata 全局事务 → movie 服务查票价
 *   → seat 服务锁座（Redis + MySQL）
 *   → Kafka 事件 → RocketMQ 延迟关单消息 → 取消时释放座位
 *
 * 怎么跑：
 *   k6 run loadtest/order-flow.js
 *   k6 run -e VUS=50 -e USERS=100 loadtest/order-flow.js
 *   k6 run -e VUS=50 -e USERS=100 -e DURATION=5m loadtest/order-flow.js
 *
 *   压测建议带上详细输出，失败原因和标签就能直接筛出来：
 *   k6 run --out json=loadtest/order-result.json -e VUS=50 -e USERS=100 loadtest/order-flow.js
 *   # 查失败样本:
 *   jq -c 'select(.metric=="order_failures")' loadtest/order-result.json
 *
 * 硬约束（不满足会直接报错退出）：
 *   - USERS 必须 >= VUS：每个 VU 独占一个用户。
 *     下单入口对 userId 加了 Redisson 锁，多个 VU 共用同一个用户会互相
 *     抢锁，大量出现「操作太频繁」，测出来的不是服务能力。
 *   - 免费座位数必须 >= VUS：每个 VU 独占一个座位，座位可以在迭代间复用。
 *     不够就先执行 loadtest/seed-loadtest.sql 扩容场次和座位。
 * ============================================================================
 */

import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

const BASE = __ENV.BASE || 'http://127.0.0.1:8080';

// 并发 VU 数和预注册用户数
const VUS = Number(__ENV.VUS || 50);
const USERS = Number(__ENV.USERS || 100);
const DURATION = __ENV.DURATION || '2m';

// 压测用户统一用这个前缀，方便 SQL 清理：WHERE username LIKE 'lt%'
// RUN_ID 固定的话，重复运行会复用同一批用户，不会无限往库里堆数据。
const RUN_ID = __ENV.RUN_ID || 'default';
const USER_PREFIX = `lt${RUN_ID}_`;
const PASSWORD = __ENV.PASSWORD || '123456';

// ---------------- 自定义指标 ----------------

// 业务成功率：body.code === 200 才算成功
const businessOk = new Rate('business_ok');

// 下单成功次数（真正的业务吞吐）
const ordersCreated = new Counter('orders_created');

// 失败次数按原因打标签，方便在结果里定位是哪一类问题
const orderFailures = new Counter('order_failures');

// 从发下单请求到拿到 orderNo 的耗时
const createTrend = new Trend('order_create_ms');

export const options = {
  // setup() 要批量注册用户，默认 60 秒不够。
  // 注册接口内部做 BCrypt（rounds=10），单次约几十到一百多毫秒，100 个用户要十几秒。
  setupTimeout: '10m',
  // 这段是 k6 的场景（scenario）定义，决定压测怎么发流量
  // 场景负责“怎么压”，阈值负责“压出来算不算通过”
  scenarios: {
    // orderLoop 是场景名，随便起，仅用于报告里区分。
    orderLoop: {
      // constant-vus：在 DURATION 内保持固定并发，适合测稳态吞吐
      executor: 'constant-vus',
      vus: VUS,
      duration: DURATION,
      // 结束时给在途请求留时间，避免中途打断产生大量「未完成」数据
      gracefulStop: '30s',
    },
  },
  // 阈值负责“压出来算不算通过”
  thresholds: {
    // 业务成功率阈值。座位竞争可能导致少量失败，留 2% 余量。
    business_ok: ['rate>0.98'],
    // 下单链路包含 Seata + 1 次 Feign + Redis + 两次 MQ，阈值比读接口宽松
    // 请求的时候要带上 tags: { name: 'createOrder' } 才能匹配
    'http_req_duration{name:createOrder}': ['p(95)<1000', 'p(99)<2500'],
    'http_req_duration{name:cancelOrder}': ['p(95)<800'],
    // HTTP 层失败（网络、5xx、网关 429）应该很少
    http_req_failed: ['rate<0.01'],
    // 如果你想让失败信息更精确，可以考虑把 checks 换成按检查名筛的子指标
    // 'checks{check:create order 成功}': ['rate>0.99'],
    // 'checks{check:cancel order 成功}': ['rate>0.99'],
    checks: ['rate>0.98'],
  },
};

/**
 * 只有第一次运行会真正注册用户；之后复用（注册返回「用户名已被占用」就跳过）。
 *
 * 注意：注册时每个新用户会得到 1000 元初始余额（ticket.account.initial-balance）。
 * 下单不再冻结账户余额，本脚本只走「下单 → 取消」，不涉及资金变动。
 */
export function setup() {
  if (USERS < VUS) {
    throw new Error(`USERS(${USERS}) 必须 >= VUS(${VUS})：每个 VU 需要独占一个用户`);
  }

  const headers = { headers: { 'Content-Type': 'application/json' } };

  // ---------- 1. 批量注册 + 登录，拿到 token ----------
  const users = [];
  for (let i = 0; i < USERS; i++) {
    const username = `${USER_PREFIX}${i}`;
    const registerBody = JSON.stringify({
      username,
      password: PASSWORD,
      nickname: 'loadtest',
    });
    /**
     * tags 是给这次请求的指标样本打元数据标签，k6 按标签把指标切成不同子集，主要解决两个问题：看清是哪个接口、让阈值能单独盯某个接口
     *
     * name 是特殊的 URL 分组标签
     * k6 的 HTTP 请求默认带一个 name 标签，默认值就是完整 URL。像这样：
     *
     * /api/order/ORDER202611090001/cancel —— orderNo 是动态的
     * /api/seat/map/3、/api/seat/map/4 —— scheduleId 是动态的
     * 如果不覆盖，每个不同的 URL 都会变成一个独立的指标序列，结果里就是成百上千条 http_req_duration，既没法看，也没法写阈值（你不可能给每个 orderNo 写一条阈值）。
     *
     * tags: { name: 'cancelOrder' } 就是把这一组动态 URL 折叠成一个逻辑指标，结果里统一显示为 cancelOrder。
     * @type {*|Promise<any>}
     */
    const reg = http.post(`${BASE}/api/user/register`, registerBody, {
      ...headers,
      tags: { name: 'register' },
    });
    const regJson = safeJson(reg);

    // 重复运行场景：用户名已存在是正常的，继续登录即可
    if (!regJson || regJson.code !== 200) {
      // 等价于: const message = regJson?.message || '';
      const message = (regJson && regJson.message) || '';
      if (!message.includes('已被占用')) {
        throw new Error(`注册失败 ${username}: HTTP ${reg.status} body=${reg.body}`);
      }
    }

    const loginBody = JSON.stringify({ username, password: PASSWORD });
    const login = http.post(`${BASE}/api/user/login`, loginBody, {
      ...headers,
      tags: { name: 'login' },
    });
    const loginJson = safeJson(login);
    if (!loginJson || loginJson.code !== 200 || !loginJson.data || !loginJson.data.token) {
      throw new Error(`登录失败 ${username}: HTTP ${login.status} body=${login.body}`);
    }

    users.push({ username, token: loginJson.data.token });
  }

  // ---------- 2. 动态发现场次和免费座位 ----------
  const seats = collectFreeSeats();
  if (seats.length === 0) {
    throw new Error('没有免费座位。检查场次是否已售罄，或执行 loadtest/seed-loadtest.sql 扩容');
  }
  if (seats.length < VUS) {
    throw new Error(
      `免费座位只有 ${seats.length} 个，少于 VUS=${VUS}。` +
      `请降低 VUS，或执行 loadtest/seed-loadtest.sql 扩容场次和座位`
    );
  }

  console.log(`[setup] 用户 ${users.length} 个，免费座位 ${seats.length} 个，开始 VUS=${VUS} 压测`);
  return { users, seats };
}

/**
 * 每个 VU 按固定节奏执行：下单 → 取消 → 短暂停顿 → 下一轮。
 *
 * 每个 VU 固定使用自己的用户和座位：
 *   - 用户固定：避免同一用户并发下单被 Redisson 锁拦下
 *   - 座位固定：取消会立即释放座位，下一轮可以继续用同一个座位
 */
export default function (data) {
  // __VU 从 1 开始，所以先减 1 再取模
  const user = data.users[(__VU - 1) % data.users.length];
  const seat = data.seats[(__VU - 1) % data.seats.length];

  const headers = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${user.token}`,
  };

  // ---------- 1. 下单 ----------
  const createStart = Date.now();
  const create = http.post(
    `${BASE}/api/order`,
    JSON.stringify({ scheduleId: seat.scheduleId, seatIds: [seat.seatId] }),
    { headers, tags: { name: 'createOrder' } }
  );
  createTrend.add(Date.now() - createStart);

  const createJson = safeJson(create);
  const created = !!(
    create.status === 200 &&
    createJson &&
    createJson.code === 200 &&
    createJson.data &&
    createJson.data.orderNo
  );

  if (!created) {
    businessOk.add(false);
    orderFailures.add(1, { reason: classifyFailure(create, createJson) });
    // () => false 是无条件返回 false
    // k6 check() 的签名
    // check(val, sets, [tags])
    //
    // val：任意值，会原样传给 sets 里的每个函数；
    // sets：{ 检查名: (val) => boolean }；
    // 返回值不参与判定，判定结果汇总进内置的 checks 指标。
    // read.js:187 —— 这里 res 真的被用了
    // check(res, { 'HTTP 200': (r) => r.status === 200 });
    // 这里create没有被用到,可以替换为null
    check(create, { 'create order 成功': () => false });
    // 失败后稍微退避，避免同一种失败状态把结果刷屏
    sleep(0.5);
    return;
  }

  businessOk.add(true);
  ordersCreated.add(1);
  check(create, { 'create order 成功': () => true });
  const orderNo = createJson.data.orderNo;

  // ---------- 2. 取消 ----------
  // 取消是同步的：返回 200 时座位已经在 Redis 和 MySQL 里都释放了，
  // 所以下一轮可以安全地继续使用同一个座位。
  const cancel = http.post(`${BASE}/api/order/${orderNo}/cancel`, null, {
    headers,
    tags: { name: 'cancelOrder' },
  });
  const cancelJson = safeJson(cancel);
  const cancelled = !!(cancel.status === 200 && cancelJson && cancelJson.code === 200);

  businessOk.add(cancelled);
  if (!cancelled) {
    orderFailures.add(1, { reason: classifyCancelFailure(cancel, cancelJson) });
  }
  check(cancel, { 'cancel order 成功': () => cancelled });

  // 模拟用户操作间隔。不要把 sleep 去掉：那样测到的是机器极限，
  // 而且会让 RocketMQ/Kafka/MySQL 承受不真实的突发流量。
  sleep(0.1 + Math.random() * 0.3);
}

// ---------------------------------------------------------------------------
// 工具函数
// ---------------------------------------------------------------------------

function safeJson(res) {
  try {
    return res.json();
  } catch (e) {
    return null;
  }
}

/**
 * 先查影片 → 再查场次 → 再查座位图，收集所有状态为 0（可售）的座位。
 *
 * 为什么不用 SQL 写死座位 ID：
 *   seat 表主键是自增的，扩容场次后 ID 会变；通过 API 发现最稳。
 *   而且这样能自动跳过已经被售出/锁定的座位。
 */
function collectFreeSeats() {
  const seats = [];
  const moviesRes = http.get(`${BASE}/api/movie/list`, { tags: { name: 'movieList' } });
  const moviesJson = safeJson(moviesRes);
  if (!moviesJson || moviesJson.code !== 200 || !Array.isArray(moviesJson.data)) {
    throw new Error(`获取影片列表失败: HTTP ${moviesRes.status} body=${moviesRes.body}`);
  }

  for (const movie of moviesJson.data) {
    const listRes = http.get(`${BASE}/api/schedule/list?movieId=${movie.id}`, {
      tags: { name: 'scheduleList' },
    });
    const listJson = safeJson(listRes);
    if (!listJson || listJson.code !== 200 || !Array.isArray(listJson.data)) continue;

    for (const schedule of listJson.data) {
      const mapRes = http.get(`${BASE}/api/seat/map/${schedule.id}`, {
        tags: { name: 'seatMap' },
      });
      const mapJson = safeJson(mapRes);
      if (!mapJson || mapJson.code !== 200 || !mapJson.data) continue;

      for (const s of mapJson.data.seats) {
        if (s.status === 0) {
          seats.push({ scheduleId: schedule.id, seatId: s.seatId });
        }
      }
    }
  }
  return seats;
}

/**
 * 失败原因归类。只用于打标签，方便在结果里一眼看出问题类型。
 * 消息文本来自后端的 BusinessException；如果后端改了文案，会落到 other。
 */
function classifyFailure(res, json) {
  if (res.status === 429) return 'gateway_429';
  if (res.status >= 500) return 'http_5xx';
  if (res.status !== 200) return `http_${res.status}`;

  const msg = (json && json.message) || '';
  if (msg.includes('过于频繁')) return 'sentinel_rate_limited';
  if (msg.includes('操作太频繁')) return 'user_lock_contention';
  if (msg.includes('座位已被占用') || msg.includes('座位已售出')) return 'seat_occupied';
  if (msg.includes('未支付的订单')) return 'pending_order_limit';
  if (msg.includes('余额')) return 'insufficient_balance';
  if (msg.includes('未登录') || msg.includes('登录已过期')) return 'auth';
  return 'other';
}

function classifyCancelFailure(res, json) {
  if (res.status === 429) return 'cancel_gateway_429';
  if (res.status >= 500) return 'cancel_http_5xx';
  if (res.status !== 200) return `cancel_http_${res.status}`;
  const msg = (json && json.message) || '';
  if (msg.includes('过于频繁')) return 'cancel_sentinel_rate_limited';
  if (msg.includes('状态已变更')) return 'cancel_state_changed';
  return 'cancel_other';
}
