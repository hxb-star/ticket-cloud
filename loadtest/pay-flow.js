/**
 * ============================================================================
 * 全链路一次性压测：下单 → 预支付 → 模拟微信回调 → 轮询出票（k6）
 * ============================================================================
 *
 * 和 order-flow.js 的区别：
 *   order-flow.js 是「下单 → 取消」可持续闭环，用来测写链路吞吐。
 *   pay-flow.js 是「下单 → 支付 → 出票」，订单会进入 COMPLETED、座位永久售出，
 *   所以它只能跑一轮，用来验证支付、Kafka 消费、订单状态流转和出票是否正确。
 *
 * ⚠ 支付接口已经改过一轮：
 *   旧脚本直接 POST /api/payment {orderNo, channel:'MOCK'}，那个接口不存在了。
 *   现在的流程是微信 Native 支付：
 *     1. POST /api/payment/prepay {orderNo}            拿 paymentNo + codeUrl
 *     2. POST /api/payment/mock/{paymentNo}/pay        模拟微信支付成功回调（仅 mock 模式）
 *     3. Kafka ticket.payment.succeeded                 order-service 异步消费
 *     4. 订单 PENDING_PAYMENT → COMPLETED，同时给每个座位出票
 *   真实微信模式下没有第 2 步（要真人扫码），本脚本只适用于
 *   ticket.wechatpay.mode=mock（项目默认值）。
 *
 * 怎么跑：
 *   k6 run loadtest/pay-flow.js
 *   k6 run -e VUS=20 -e USERS=20 loadtest/pay-flow.js
 *
 * 一次性意味着：
 *   - 每个 VU 只执行 1 次（per-vu-iterations, iterations: 1）
 *   - 执行前要保证有足够的免费座位
 *   - 重复压测前必须先跑 loadtest/reset-loadtest-data.sql（破坏性，见文件内警告）
 *
 * 验证的完整链路：
 *   POST /api/order                  创建订单（Seata 全局事务：订单 + 锁座）
 *   POST /api/payment/prepay         创建支付单，向微信（mock）下单
 *   POST /api/payment/mock/{no}/pay  模拟微信回调 → 支付流水 SUCCESS + 发 Kafka
 *   Kafka 消费者                     订单 PENDING_PAYMENT → COMPLETED + 插票
 *   GET  /api/order/{orderNo}        轮询直到状态变成 COMPLETED
 *   GET  /api/order/{orderNo}/tickets 校验票数和座位数一致
 * ============================================================================
 */

import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

const BASE = __ENV.BASE || 'http://127.0.0.1:8080';

const VUS = Number(__ENV.VUS || 20);
const USERS = Number(__ENV.USERS || 20);

// 和 order-flow.js 共用用户池：固定前缀 + RUN_ID，重复运行复用同一批用户
const RUN_ID = __ENV.RUN_ID || 'default';
const USER_PREFIX = `lt${RUN_ID}_`;
const PASSWORD = __ENV.PASSWORD || '123456';

// 轮询订单最终状态：最多查 40 次，每次间隔 250ms，总计约 10 秒。
// 支付回调后订单由 Kafka 消费者异步推进，不能用同步断言。
const POLL_MAX = 40;
const POLL_INTERVAL = 0.25;

// ---------------- 自定义指标 ----------------

// 逐步统计业务成功率（下单 / 预支付 / 模拟支付 / 结算 / 出票）
const businessOk = new Rate('business_ok');
const ordersCompleted = new Counter('orders_completed');
const ticketsIssued = new Counter('tickets_issued');
const failures = new Counter('pay_flow_failures');
const settleTrend = new Trend('pay_settle_ms');

export const options = {
  setupTimeout: '10m',

  scenarios: {
    payOnce: {
      // per-vu-iterations：每个 VU 执行 iterations 次后结束。
      // iterations: 1 表示每个 VU 只完整走一遍，不会重复消耗座位。
      executor: 'per-vu-iterations',
      vus: VUS,
      iterations: 1,
      maxDuration: '10m',
    },
  },

  thresholds: {
    // 支付是 Kafka 异步落账，允许少量慢请求；但业务最终必须成功
    business_ok: ['rate>0.95'],
    'http_req_duration{name:createOrder}': ['p(95)<1500', 'p(99)<3000'],
    'http_req_duration{name:prepay}': ['p(95)<1200'],
    'http_req_duration{name:mockPay}': ['p(95)<800'],
    // 从支付回调成功到订单变 COMPLETED 的耗时（包含 Kafka 消费 + 出票）
    pay_settle_ms: ['p(95)<5000'],
    checks: ['rate>0.95'],
  },
};

/**
 * setup(): 准备用户和座位。只执行一次。
 */
export function setup() {
  if (USERS < VUS) {
    throw new Error(`USERS(${USERS}) 必须 >= VUS(${VUS})：每个 VU 需要独占一个用户`);
  }

  const headers = { headers: { 'Content-Type': 'application/json' } };

  const users = [];
  for (let i = 0; i < USERS; i++) {
    const username = `${USER_PREFIX}${i}`;
    const registerBody = JSON.stringify({ username, password: PASSWORD, nickname: 'loadtest' });

    const reg = http.post(`${BASE}/api/user/register`, registerBody, {
      ...headers,
      tags: { name: 'register' },
    });
    const regJson = safeJson(reg);
    if (!regJson || regJson.code !== 200) {
      const message = (regJson && regJson.message) || '';
      if (!message.includes('已被占用')) {
        throw new Error(`注册失败 ${username}: HTTP ${reg.status} body=${reg.body}`);
      }
    }

    const login = http.post(
      `${BASE}/api/user/login`,
      JSON.stringify({ username, password: PASSWORD }),
      { ...headers, tags: { name: 'login' } }
    );
    const loginJson = safeJson(login);
    if (!loginJson || loginJson.code !== 200 || !loginJson.data || !loginJson.data.token) {
      throw new Error(`登录失败 ${username}: HTTP ${login.status} body=${login.body}`);
    }
    users.push({ username, token: loginJson.data.token });
  }

  const seats = collectFreeSeats();
  if (seats.length < VUS) {
    throw new Error(
      `免费座位只有 ${seats.length} 个，少于 VUS=${VUS}。` +
      `请降低 VUS，或执行 loadtest/seed-loadtest.sql 扩容；如果上一轮支付压测把座位买光了，` +
      `先执行 loadtest/reset-loadtest-data.sql 复位`
    );
  }

  console.log(`[setup] 用户 ${users.length} 个，免费座位 ${seats.length} 个`);
  return { users, seats };
}

export default function (data) {
  const user = data.users[(__VU - 1) % data.users.length];
  const seat = data.seats[(__VU - 1) % data.seats.length];

  const headers = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${user.token}`,
  };

  // ---------- 1. 下单 ----------
  const create = http.post(
    `${BASE}/api/order`,
    JSON.stringify({ scheduleId: seat.scheduleId, seatIds: [seat.seatId] }),
    { headers, tags: { name: 'createOrder' } }
  );
  const createJson = safeJson(create);
  if (!isOk(create, createJson)) {
    businessOk.add(false);
    /**
     * 含义：
     *
     * 给指标 `pay_flow_failures` **+1**，并且带上标签（tags）：
     * `step: 'create'`
     * `reason: classify(create, createJson)` 的返回值
     */
    failures.add(1, { step: 'create', reason: classify(create, createJson) });
    check(create, { 'create order 成功': () => false });
    return;
  }
  const orderNo = createJson.data.orderNo;

  // ---------- 2. 预支付 ----------
  // 微信 Native 下单，返回 paymentNo 和 codeUrl（二维码内容）。
  // 同一个订单重复调用会复用已有支付单，不会重复创建。
  const prepay = http.post(
    `${BASE}/api/payment/prepay`,
    JSON.stringify({ orderNo }),
    { headers, tags: { name: 'prepay' } }
  );
  const prepayJson = safeJson(prepay);
  if (!isOk(prepay, prepayJson) || !prepayJson.data || !prepayJson.data.paymentNo) {
    businessOk.add(false);
    failures.add(1, { step: 'prepay', reason: classify(prepay, prepayJson) });
    check(prepay, { 'prepay 成功': () => false });
    return;
  }
  const paymentNo = prepayJson.data.paymentNo;
  const isMock = prepayJson.data.mock;

  if (!isMock) {
    // 真实微信模式下没有「模拟支付」接口，脚本无法自动完成扫码。
    businessOk.add(false);
    failures.add(1, { step: 'prepay', reason: 'not_mock_mode' });
    check(prepay, { 'prepay 处于 mock 模式': () => false });
    return;
  }

  // ---------- 3. 模拟微信支付成功 ----------
  // 这一步会同步调 payment-service 自己的 /api/payment/notify/wechat，
  // 把支付流水置 SUCCESS 并发 Kafka 事件；订单状态仍由 order-service 异步推进。
  const pay = http.post(`${BASE}/api/payment/mock/${paymentNo}/pay`, null, {
    headers,
    tags: { name: 'mockPay' },
  });
  const payJson = safeJson(pay);
  if (!isOk(pay, payJson)) {
    businessOk.add(false);
    failures.add(1, { step: 'mockPay', reason: classify(pay, payJson) });
    check(pay, { 'mock pay 成功': () => false });
    return;
  }
  check(pay, { 'mock pay 成功': () => true });

  // ---------- 4. 等待订单变成 COMPLETED 并出票 ----------
  // ticket.payment.succeeded 由 order-service 的 PaymentSucceededConsumer 消费，
  // 在同一个本地事务里完成「PENDING_PAYMENT → COMPLETED」和「插票」。
  const settleStart = Date.now();
  let status = '';
  for (let i = 0; i < POLL_MAX; i++) {
    const detail = http.get(`${BASE}/api/order/${orderNo}`, {
      headers,
      tags: { name: 'orderDetail' },
    });
    const detailJson = safeJson(detail);
    status = detailJson && detailJson.data ? detailJson.data.status : '';
    if (status === 'COMPLETED') break;
    sleep(POLL_INTERVAL);
  }
  settleTrend.add(Date.now() - settleStart);

  const completed = status === 'COMPLETED';
  businessOk.add(completed);
  check(status, {
    [`订单最终状态为 COMPLETED（实际 ${status || '空'}）`]: () => completed,
  });
  if (!completed) {
    failures.add(1, { step: 'settle', reason: status || 'unknown' });
    return;
  }
  ordersCompleted.add(1);

  // ---------- 5. 校验出票 ----------
  // 一个座位一张票：票数必须和下单时的座位数一致。
  // 票在 COMPLETED 的同一个事务里写入，所以这里不需要再等。
  const ticketRes = http.get(`${BASE}/api/order/${orderNo}/tickets`, {
    headers,
    tags: { name: 'orderTickets' },
  });
  const ticketJson = safeJson(ticketRes);
  const ticketCount =
    ticketJson && ticketJson.code === 200 && Array.isArray(ticketJson.data)
      ? ticketJson.data.length
      : -1;

  const issued = ticketCount === 1;
  businessOk.add(issued);
  if (issued) {
    ticketsIssued.add(ticketCount);
  } else {
    failures.add(1, { step: 'tickets', reason: `ticket_count=${ticketCount}` });
  }
  check(ticketRes, {
    [`订单出票 1 张（实际 ${ticketCount}）`]: () => issued,
  });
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

function isOk(res, json) {
  return !!(res.status === 200 && json && json.code === 200);
}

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
      const mapRes = http.get(`${BASE}/api/seat/map/${schedule.id}`, { tags: { name: 'seatMap' } });
      const mapJson = safeJson(mapRes);
      if (!mapJson || mapJson.code !== 200 || !mapJson.data) continue;
      for (const s of mapJson.data.seats) {
        if (s.status === 0) seats.push({ scheduleId: schedule.id, seatId: s.seatId });
      }
    }
  }
  return seats;
}

function classify(res, json) {
  if (res.status === 429) return 'gateway_429';
  if (res.status >= 500) return 'http_5xx';
  if (res.status !== 200) return `http_${res.status}`;
  const msg = (json && json.message) || '';
  if (msg.includes('过于频繁')) return 'sentinel_rate_limited';
  if (msg.includes('操作太频繁')) return 'user_lock_contention';
  if (msg.includes('座位已被占用') || msg.includes('座位已售出')) return 'seat_occupied';
  if (msg.includes('未支付的订单')) return 'pending_order_limit';
  if (msg.includes('支付单正在创建')) return 'prepay_in_progress';
  if (msg.includes('支付下单失败') || msg.includes('模拟回调')) return 'mock_payment_failed';
  if (msg.includes('订单状态不是待支付')) return 'order_not_payable';
  if (msg.includes('订单已过期')) return 'order_expired';
  if (msg.includes('无权')) return 'forbidden';
  return 'other';
}
