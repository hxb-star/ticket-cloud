# 微信支付（Native 扫码）接入设计

> 状态：待评审
> 日期：2026-11-29
> 范围：ticket-payment-service 对接微信支付 APIv3 Native 扫码支付；含主动查单、超时关单同步。不含退款、对账单报表。

## 1. 结论

- 按微信支付 APIv3 协议手写客户端，**同一套代码支持 `mock` 与 `real` 两种模式**，切换只改配置。
- mock 模式在 payment-service 内嵌一个模拟微信网关，实现与微信相同的 `/v3` 接口；客户端通过 HTTP 访问它，因此签名、应答验签、回调解密在本地就会真实执行。
- 支付成功的下游事件格式保持 `ticket.payment.succeeded` 不变，order-service / notification-service 无需修改。
- 删除现有的同步模拟支付接口 `POST /api/payment`，只保留一条支付路径。

## 2. 目标与非目标

### 目标

1. 用户下单后可以获取微信 Native 支付二维码，扫码完成支付。
2. 支付结果通过微信回调驱动：验签、解密、金额校验、幂等落库、可靠发事件。
3. 回调丢失时，定时主动查单补单。
4. 订单超时取消时，同步关闭微信支付单，避免过期后仍可付款。
5. 本地无商户资质时，用 mock 网关跑通完整链路。
6. 将来拿到真实商户资质后，只改配置即可切换真实微信。

### 非目标

- 退款、部分退款、退款回调。
- 微信账单下载与运营对账。
- JSAPI / H5 / 小程序支付。
- 多商户、多 AppID。
- 支付服务的多实例调度锁（单实例假设，文档标注）。

## 3. 现状与约束

| 项 | 现状 | 本次变化 |
|---|---|---|
| 支付方式 | `POST /api/payment` 同步随机成功/失败 | 改为 Native 扫码 + 回调异步确认 |
| payment 表 | `payment_no/order_no/user_id/amount/channel/status/paid_at/created_at` | 增加预支付单、二维码、交易状态等列 |
| 事件 | 支付服务写流水后发 `ticket.payment.succeeded` | 改为回调/查单确认后发，消息体不变 |
| 订单 | `PENDING_PAYMENT → PAID_UNSETTLED → PAID` | 不改 |
| 关单 | 订单超时取消只释放座位/解冻余额 | payment-service 监听 `ticket.order.cancelled` 关微信单 |
| 前端 | PaymentView 点“立即支付”直接调同步接口 | 改为获取二维码 + 轮询 |
| 网关鉴权 | `/api/payment/**` 需要 JWT | 放行 `/api/payment/notify/` |

## 4. 方案选择

| 方案 | 做法 | 优点 | 缺点 | 结论 |
|---|---|---|---|---|
| **A** | 手写 APIv3 客户端 + HTTP mock 网关 | mock 与 real 同一条代码路径；可本地验证签名/验签/解密；换配置即真连 | 代码量较大 | **采用** |
| B | 抽象 Gateway 接口，mock 走内存 | 代码少 | 签名/验签/解密只在真实模式才执行，本地无法验证 | 不采用 |
| C | 官方 `wechatpay-java` SDK | 省去协议实现 | SDK 接口域名固定，无法指向本地 mock；当前无资质无法联调 | 不采用 |

## 5. 总体架构

```
frontend (Vue)
   │ POST /api/payment/prepay
   ▼
gateway ──► payment-service
              ├── PaymentService            创建/复用支付流水、调用微信下单
              ├── WechatPayClient           下单 / 查单 / 关单（签名 + 应答验签）
              ├── WechatPayCallbackVerifier 回调验签 + AES-256-GCM 解密
              ├── PaymentNotifyService      校验、幂等落库、发 Kafka
              ├── PaymentReconcileJob       定时查单补单
              ├── OrderCancelledConsumer    监听 order.cancelled，关闭微信单
              └── mock/MockWechatPay*       模拟微信 /v3 网关（仅 mock 模式）
```

- mock 模式：`ticket.wechatpay.base-url = http://127.0.0.1:${server.port}/mock/wechatpay`。
- real 模式：`base-url = https://api.mch.weixin.qq.com`，读取真实商户私钥与微信平台公钥（证书）。
- 两种模式共用 `WechatPayClient`，差异只在配置和 mock 网关是否注册。

### 主流程时序

```
用户           前端                 payment-service                  order-service
 │ 下单 ─────────────────────────────────────────────────────────────►│ 创建订单 PENDING_PAYMENT
 │               │ POST /prepay ──────►│ 校验订单归属/状态/未过期
 │               │                      │ 创建 INIT 流水
 │               │                      │ 调微信 Native 下单 ──►（mock 网关 / 真实微信）
 │               │◄─ codeUrl ──────────│ 保存 prepay_id/code_url
 │ 扫码支付 ──────────────────────────►│ 微信回调 /notify/wechat
 │               │                      │ 验签 + 解密 + 金额校验
 │               │                      │ payment → SUCCESS
 │               │                      │ 发 Kafka payment.succeeded ─────►│ 置 PAID、扣款
 │               │ 轮询订单状态 ────────►│                                  │
 │               │◄─ PAID ─────────────│                                  │
```

## 6. 数据模型

### 6.1 payment 表变更

在现有表上新增：

| 列 | 类型 | 说明 |
|---|---|---|
| `prepay_id` | VARCHAR(64) | 微信预支付交易会话标识 |
| `code_url` | VARCHAR(512) | Native 二维码链接 |
| `trade_state` | VARCHAR(32) | NOTPAY / SUCCESS / CLOSED / REVOKED / PAYERROR |
| `transaction_id` | VARCHAR(64) | 微信支付交易号 |
| `event_published` | TINYINT(1) NOT NULL DEFAULT 0 | 支付成功事件是否已成功发送 |
| `updated_at` | DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP | 更新时间 |
| `active_order_no` | VARCHAR(32) GENERATED ALWAYS AS (IF(status = 'INIT', order_no, NULL)) STORED | 保证同一订单只有一条 INIT 流水 |
| `uk_active_order` | UNIQUE(active_order_no) | 并发 prepay 的兜底 |
| `idx_status_created` | (status, created_at) | 查单任务扫描 |
| `idx_order_status` | (order_no, status) | 按订单查支付单 |

`status` 语义：`INIT`（已下单未支付）、`SUCCESS`、`FAILED`（下单或支付失败）、`CLOSED`（已关单/撤销）。

`active_order_no` 为生成列：只有 `INIT` 行参与唯一约束，历史行都是 NULL，MySQL 唯一索引允许多个 NULL。状态推进到 `SUCCESS/FAILED/CLOSED` 后自动释放唯一槽位。

### 6.2 金额

- `payment.amount` 继续存元（DECIMAL(10,2)），对前端展示不变。
- 调微信时转分：`amount.movePointRight(2).intValueExact()`；超过两位小数或溢出不合法时拒绝下单。
- 回调校验 `amount.total` 与本地换算后的分值严格相等，不等则拒绝并告警。

## 7. 接口契约

### 7.1 `POST /api/payment/prepay`

请求（需 JWT）：

```json
{ "orderNo": "20261129120000ABCD", "channel": "WECHAT" }
```

响应：

```json
{
  "code": 200,
  "data": {
    "paymentNo": "PAY20261129120000123456",
    "codeUrl": "weixin://wxpay/bizpayurl?pr=xxxx",
    "expiresAt": "2026-11-29T12:15:00",
    "mock": true
  }
}
```

规则：

1. 调用 order-service 查订单，校验存在、归属当前用户、状态 `PENDING_PAYMENT`、`expireAt` 未过。
2. 先查该订单是否已有可用 `INIT` 流水（`code_url` 非空且创建时间在 2 小时内），有则直接返回。
3. 否则插入新流水（status=INIT），调用微信 Native 下单，回写 `prepay_id`/`code_url`/`trade_state=NOTPAY`。
4. 下单失败：流水置 `FAILED`，返回业务错误。
5. 并发重复 prepay 由 `uk_active_order` 兜底：捕获唯一键冲突后重新查询并返回已有的 INIT 流水。

微信 Native 下单参数：

```json
{
  "appid": "{appId}",
  "mchid": "{mchId}",
  "description": "电影票 {orderNo}",
  "out_trade_no": "{paymentNo}",
  "time_expire": "{订单 expireAt 的 RFC3339 表示}",
  "notify_url": "{notifyUrl}",
  "amount": { "total": 9000, "currency": "CNY" },
  "attach": "{orderNo}"
}
```

### 7.2 `GET /api/payment/{paymentNo}`

需 JWT，校验归属。返回：

```json
{
  "paymentNo": "PAY...",
  "orderNo": "...",
  "status": "INIT",
  "tradeState": "NOTPAY",
  "paidAt": null
}
```

### 7.3 `POST /api/payment/notify/wechat`

微信回调入口，网关放行，不做 JWT。

处理顺序：

1. 读取原始 body（`@RequestBody String`），校验请求头 `Wechatpay-Timestamp` 与当前时间差不超过 5 分钟。
2. 用微信平台公钥验证 `Wechatpay-Signature`，签名串：`timestamp\nnonce\nbody\n`。
3. 解析 body，用 APIv3 密钥对 `resource` 做 AES-256-GCM 解密，得到交易 JSON。
4. 校验 `appid`、`mchid`、`out_trade_no` 存在、金额一致。
5. `trade_state == SUCCESS`：幂等更新为 `SUCCESS`，记录 `transaction_id/paid_at/trade_state`。
   - 正常情况是 `INIT → SUCCESS`。
   - 若本地已是 `CLOSED`（订单取消时关单，但微信侧实际已支付），以微信为准改为 `SUCCESS`，并记录 `ticket.payment.late_paid` 告警指标，交人工对账。
   - 若本地是 `FAILED` 但微信确认成功，同样以微信为准修正为 `SUCCESS`。
6. 发送 Kafka `ticket.payment.succeeded`（消息体不变），成功后置 `event_published=1`。
7. 返回 HTTP 200 `{"code":"SUCCESS","message":"成功"}`；验签失败返回 401，金额/商户不符返回 400，Kafka 发送失败返回 500（微信会重投）。

幂等：

- 状态更新只在 `status <> 'SUCCESS'` 时执行；已是 `SUCCESS` 时不重复改状态。
- `event_published=1` 时直接返回 200，不再发事件。
- 先发 Kafka 再置标记：若发送成功后进程崩溃，重投会再发一次，下游消费者本身幂等，属于可接受的 at-least-once。
- Kafka 发送使用 `send(...).get(3, SECONDS)`，失败抛异常 → HTTP 500 → 微信重投。

### 7.4 `POST /api/payment/mock/{paymentNo}/pay`

仅 mock 模式，需 JWT，校验归属。

1. 读取支付单，要求 `INIT`。
2. 构造交易成功通知（含 `transaction_id`、`amount`、`trade_state=SUCCESS`）。
3. 用 mock 平台私钥签名、用 APIv3 密钥加密，POST 到 `notifyUrl`。
4. 返回 200；前端继续轮询订单状态。

### 7.5 模拟微信网关 `/mock/wechatpay/v3/**`

仅 `mode=mock` 时注册；拒绝非本机来源。

| 方法 | 路径 | 行为 |
|---|---|---|
| POST | `/v3/pay/transactions/native` | 校验商户请求签名，校验金额与本地流水一致，返回 `code_url` |
| GET | `/v3/pay/transactions/out-trade-no/{no}?mchid=` | 从 payment 表映射 `trade_state` |
| POST | `/v3/pay/transactions/out-trade-no/{no}/close` | 已支付返回 `ORDERPAID` 错误，否则置 `CLOSED` 并返回 204 |

- 请求验签使用从商户私钥推导出的公钥；响应使用 mock 平台私钥签名，响应头带 `Wechatpay-Serial/Nonce/Signature/Timestamp`。
- `code_url` 固定格式：`weixin://wxpay/bizpayurl?pr=MOCK{paymentNo}`。

## 8. 可靠性设计

### 8.1 主动查单

`PaymentReconcileJob` 定时（默认 30 秒）扫描：

- 条件：`status = INIT AND created_at < now - 30s AND created_at > now - 24h`，每批 50 条。
- 对每条调用微信查单：
  - `SUCCESS` → 与回调走同一个 `settle` 方法（校验金额、更新、发事件）。
  - `CLOSED / REVOKED / PAYERROR` → 本地置相应终态。
  - `NOTPAY` → 不动。
- 单条失败不影响整批，记录日志和指标。
- 单实例假设；多实例需要分布式调度锁（非本次范围）。

### 8.2 超时关单同步

payment-service 新增 `OrderCancelledConsumer`：

- 新 consumer group：`ticket-payment-order-cancelled-group`，监听 `ticket.order.cancelled`。
- 收到 `orderNo` 后查该订单的 `INIT` 流水：
  - 无流水 / 已终态 → 直接 ack。
  - 调微信关单成功 → 本地置 `CLOSED / trade_state=CLOSED`，ack。
  - 微信返回 `ORDERPAID`（关单瞬间用户已付款）→ 不重试，记录告警指标，保留流水交给回调或查单处理。
  - 其他错误 → 抛异常，按现有重试 + DLT 策略处理。
- 新增 `ticket.order.cancelled.DLT` topic 声明。
- payment-service 增加 consumer 配置：独立 group、手动 ack、String 反序列化、与 order-service 相同的错误处理策略。

### 8.3 已知竞态与边界

- 订单取消与支付成功并发：钱已到账但订单已 `CANCELLED`。order-service 现有消费者会抛异常进 DLT。本次不实现自动退款，依赖告警 + 人工对账。
- 关单后迟付：本地 `CLOSED` 的流水收到微信 `SUCCESS` 回调时以微信为准修正为 `SUCCESS` 并告警。若此时同一订单已经生成了新的 `INIT` 流水，理论上存在重复支付，需人工对账（微信关单成功后正常不会再收款，属极小概率）。
- 二维码有效期：以订单 `expireAt` 为准（同时写入微信 `time_expire`）。
- mock 模式的“支付成功”不校验订单过期时间以外的风控条件，仅用于本地演练。

## 9. 前端改造

- 新增依赖 `qrcode`（生成 data URL）。
- `PaymentView.vue`：
  1. 点击“去支付” → 调 `prepay`。
  2. 展示二维码卡片：金额、订单号、二维码、剩余时间。
  3. `mock=true` 时展示“模拟扫码支付”按钮，调 `simulatePay(paymentNo)`。
  4. 继续轮询订单详情；`PAID` 后展示成功态。
  5. 订单过期或二维码失效时停止轮询并提示重新获取。
- `api/payment.ts` 增加 `prepay`、`getPayment`、`simulatePay`；删除 `payOrder`。
- `types/api.ts` 增加 `PayPrepayResult`、`PaymentStatus` 类型。

## 10. 配置项

```yaml
ticket:
  wechatpay:
    mode: mock                         # mock | real
    app-id: wx-mock-appid
    mch-id: "1900000001"
    merchant-serial-number: MOCK-MERCHANT-001
    api-v3-key: 0123456789abcdef0123456789abcdef   # 32 字节，仅本地 mock 使用
    notify-url: http://127.0.0.1:${server.port}/api/payment/notify/wechat
    base-url: http://127.0.0.1:${server.port}/mock/wechatpay
    # real 模式必填：
    merchant-private-key-path: ${WECHAT_MERCHANT_KEY:}
    platform-public-key-path: ${WECHAT_PLATFORM_PUBLIC_KEY:}
    key-dir: logs/mock-wechatpay       # mock 密钥生成目录
```

- mock 启动时若密钥文件不存在，生成 RSA 2048 两对密钥（商户 / 平台）并持久化到 `key-dir`，重启复用。
- real 模式启动时校验密钥文件存在且可解析，缺失直接启动失败（fail fast）。
- real 模式的 `notify-url` 必须是微信可从公网访问的 **HTTPS** 地址；本地调试真实环境需要内网穿透。
- real 模式 `base-url` 使用 `https://api.mch.weixin.qq.com`，`key-dir` 不生效。
- 新增配置先写在各服务本地 `application.yml`；Nacos 可后续覆盖。

## 11. 数据库迁移与脚本

1. 更新 `docker/init-sql/06-ticket-payment.sql`：新增列、生成列、唯一索引、普通索引。
2. 新增 `docker/init-sql/09-wechat-payment-migration.sql`：对已有库执行 `ALTER TABLE`，可重复执行（先查 `information_schema` 或使用 `ADD COLUMN IF NOT EXISTS` 不支持的版本则用存储过程封装）。
3. 更新 `scripts/smoke-test.sh` 第 6 步：`prepay` → `mock pay` → 轮询订单变成 `PAID`。
4. 更新 `README.md` 中支付相关说明（mock 模式、真实切换步骤）。

## 12. 测试

### 单元测试

| 对象 | 用例 |
|---|---|
| `WechatPayCrypto` | 签名/验签成功与失败；AES-256-GCM 加解密 round-trip；错误 APIv3 密钥失败 |
| `WechatAmounts` | 元转分正常、两位小数、三位小数拒绝、大额溢出 |
| `PaymentService` | 订单不存在/非本人/非待支付/已过期拒绝；复用 INIT；唯一键冲突后返回已有流水 |
| `PaymentNotifyService` | 验签失败拒绝；金额不符拒绝；重复回调幂等；`event_published` 命中跳过发事件；Kafka 失败抛异常 |
| `OrderCancelledConsumer` | 无流水/已终态跳过；关单成功；`ORDERPAID` 记录告警不重试 |
| `PaymentReconcileJob` | SUCCESS 补单；CLOSED 置终态；NOTPAY 不动；单条异常不影响整批 |

### 集成测试

- MockMvc：回调无签名返回 401；mock pay 后 payment 变 SUCCESS 且 Kafka 收到事件。
- 网关：`/api/payment/notify/wechat` 无需 JWT 可访问。

### 手动验收

1. `mvn -pl ticket-payment-service test` 通过。
2. mock 全链路：登录 → 下单 → prepay → 页面出现二维码 → 模拟扫码 → 订单变 `PAID` → notification 日志出现 `TICKET_ISSUED`。
3. 主动查单：手动把 payment 置 INIT 且不触发 mock pay，修改 mock 网关状态为 SUCCESS 后，等待查单任务补单。
4. 超时关单：下单后不支付，等订单超时，确认 payment 被置 `CLOSED` 且 mock 网关收到 close 调用。
5. 真实模式配置校验：缺失密钥时启动失败并给出明确错误。

## 13. 风险与应对

| 风险 | 应对 |
|---|---|
| 手写加密实现出错 | 单测覆盖签名/验签/解密；mock 请求经过同一套代码 |
| 回调丢失 | 主动查单任务兜底 |
| 事件发送失败 | 同步发送失败返回 500 让微信重投；查单也可补发 |
| 订单取消与支付并发 | 保留现有 DLT + 告警，人工对账 |
| 多实例查单重复执行 | 记录为非目标，未来引入 ShedLock |
| mock 密钥泄露 | 仅本地生成、仅 `logs/` 目录，不进版本库 |

## 14. 验收标准

- [ ] mock 模式下完成“下单 → 扫码 → 支付成功 → 订单 PAID → 通知”全链路。
- [ ] 回调验签、解密、金额校验均有单测覆盖。
- [ ] 主动查单可以补回丢失的回调。
- [ ] 订单超时取消后，微信支付单被关闭。
- [ ] 旧同步支付接口及其前端调用全部移除。
- [ ] `scripts/smoke-test.sh` 在新流程下通过。
- [ ] 真实模式只需改配置（mode、密钥、notifyUrl），无需改代码。
