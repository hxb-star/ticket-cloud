# 关单前先关支付单

## 背景

订单超时和座位占位的时长都是 15 分钟，而关闭微信支付单是异步的：
`OrderService.doCancel()` 先 `markCancelled`、释放座位、发 `ticket.order.cancelled`，
payment-service 的 `OrderCancelledConsumer` 收到事件后才调 `wechatPayClient.close()`。

这留下一个真实窗口：

```
t=0    用户 A 下单，订单 expireAt=15min，Redis/DB 占位 15min
t=14   A 在微信侧支付成功（微信 timeExpire 允许），本地回调/对账尚未到达
t=15   超时关单：订单 CANCELLED，座位释放；之后才异步关微信支付单
t=15+  用户 B 可以锁同一座位并正常购买
t=16   A 的支付成功事件到达，订单已 CANCELLED -> 自动全额退款
```

结果不是超卖（DB 条件更新和退款兜底保证只有 B 出票），而是
**A 在截止前已付款却被迫退款、丢掉座位**。根因是释放座位前没有确认
微信侧这笔订单已经不可能再支付成功。

## 目标

建立新不变量：

> 释放座位之前，必须确认微信侧这笔订单已经不可能再支付成功。

三种可放行的情况：

1. 微信关单成功；
2. 确认该订单从未创建支付单；
3. 支付单已是终态失败（CLOSED / FAILED）。

微信返回已支付时，不取消订单，让支付事件把订单推进到 `COMPLETED`。
无法确认时（payment-service 不可用、微信调用失败）不放行。

## 非目标

- 不改支付成功后的退款逻辑，它继续作为最后一道兜底。
- 不改微信 `timeExpire`（后续可单独加回调余量）。
- 不做 order-service / payment-service 的异步两阶段状态机。
- 不改 `PaymentReconcileJob` 的主动查单逻辑。

## 接口契约

新增内部接口：

```
POST /internal/payment/close
Body: {"orderNo": "20261204..."}
Response: Result<PaymentCloseOutcome>
```

`PaymentCloseOutcome` 放在 `ticket-common` 的 `com.ticketcloud.common.result` 包，
两个服务共用：

| 枚举值 | 含义 | order-service 动作 |
|--------|------|--------------------|
| `CLOSED` | 支付单已关闭，或已是 CLOSED / FAILED 终态 | 继续取消 |
| `NO_PAYMENT` | 该订单从未创建支付单 | 继续取消 |
| `PAID` | 微信侧已支付，或本地流水已 SUCCESS | 不取消 |
| 调用失败 / fallback | 无法确认支付状态 | 不取消，返回错误等待重试 |

接口走 `/internal/**`，网关只转发 `/api/**`，外部不可达。

## payment-service

新增 `PaymentCloseService.closeForOrder(String orderNo)`：

1. `paymentMapper.selectLatestByOrderNo(orderNo)` 查最新流水。
2. 无流水 → `NO_PAYMENT`。
3. `status = SUCCESS` → 调 `settlementService.republishIfNeeded(paymentNo)`
   补发可能丢失的支付事件，让订单尽快完成 → `PAID`。
4. `status = CLOSED / FAILED` → `CLOSED`。
5. `status = INIT` → 调 `wechatPayClient.close(paymentNo)`：
   - 关闭成功 → `PaymentService.markClosed()`（保持 `status = INIT` 条件）。
     若条件更新命中 0 行，重查：已是 SUCCESS 则 `PAID`，否则 `CLOSED`。
   - 抛 `ORDERPAID` → 主动查单并 `settlementService.settle(tx)`，再
     `republishIfNeeded()`。查单或结算失败不影响结论，交给回调/对账兜底 → `PAID`。
   - 抛 `ORDERNOTEXIST` → 微信侧没有单，`markClosed` → `CLOSED`。
   - 其他 `WechatPayException` → 原样抛出，controller 返回错误。

幂等：微信 close 本身幂等；本地由 `markClosed` 的 `status = INIT` 条件更新保证。
并发：close 与支付回调同时发生时以微信 close 的结果为准——关闭成功则之后不可能
再支付成功；返回 `ORDERPAID` 则说明钱已经收了。

`PaymentService.markClosed()` 返回值由 `void` 改为 `int`（条件更新的影响行数），
现有调用方忽略返回值，源码兼容。

## order-service

### `PaymentClient`

新增：

```java
@PostMapping("/internal/payment/close")
Result<PaymentCloseOutcome> closeOrder(@RequestBody Map<String, Object> body);
```

`PaymentClientFallbackFactory` 返回 `SERVICE_UNAVAILABLE`，绝不伪装成功。

### `OrderService.doCancel()`

顺序改为：

1. 订单状态不是 `PENDING_PAYMENT` → 返回 `SKIPPED`，不调 close。
2. 调 `closeOrder`：
   - 返回非成功 → 抛 `BusinessException(SERVICE_UNAVAILABLE, "支付状态确认失败，请稍后重试")`，
     **不 markCancelled、不释放座位**。
   - `PAID` → 返回 `PAYMENT_CONFIRMED`，不取消订单。
   - `CLOSED` / `NO_PAYMENT` → 继续。
3. `markCancelled` 条件更新；返回 0 行 → `SKIPPED`。
4. 释放座位（失败只记日志，沿用现有兜底）。
5. 发 `ticket.order.cancelled`，返回 `CANCELLED`。

`doCancel` 返回一个小枚举 `CancelOutcome { CANCELLED, SKIPPED, PAYMENT_CONFIRMED }`：

- `cancel(orderNo, reason)`：`CANCELLED → true`，其余 `→ false`。
- `cancelByUser()`：
  - `CANCELLED` → 成功；
  - `SKIPPED` → `BAD_REQUEST` "订单状态已变更，请刷新后重试"；
  - `PAYMENT_CONFIRMED` → `BAD_REQUEST` "订单已支付，无法取消"。

失败策略是 fail-safe：无法确认支付状态时不关单、不放座。超时消息返回 FAILURE
交给 RocketMQ 重试，扫表任务下一轮再试；用户主动取消直接报错。座位宁可多占，
不能提前放给下一个人。

## Redis / DB 占位 TTL

`ticket.seat.lock-ttl-minutes` 从 `15` 改为 `17`（订单超时 15 + 2 分钟余量）。

- Redis 的 `trySet` TTL 和 DB 的 `lock_expire_at` 都由
  `SeatLockProperties.lockTtlMinutes` 驱动，改一个值两边同时生效。
- 原则：Redis 闸门必须比订单超时窗口活得久，避免“Redis 已空、DB 还锁着”
  的窗口。close-before-cancel 在 payment-service 不可用时会让关单推迟，
  这个余量可以覆盖重试期间的窗口。
- 回收任务的 `grace-minutes: 1` 不变，回收仍从 `lock_expire_at + 1min`
  （约第 18 分钟）开始。
- 需要同步修改：
  - `SeatLockProperties.java` 默认值；
  - `ticket-seat-service/src/main/resources/application.yml`；
  - 部署时检查 Nacos 的 `ticket-seat-service.yaml` 是否覆盖了该值。

已知窗口（非本次引入）：支付完成到回收任务把 `status` 从 1 置 2 之间，
Redis 会先过期。此时 B 能抢到 Redis key，但 DB `lockSeats` 的 `status = 0`
条件会挡住，不会超卖，只是多一次 DB 失败。

## 兜底与观测

- `OrderCancelledConsumer` 的异步 close 保留：兼容旧事件和其他取消入口，幂等。
- `PaymentSucceededConsumer` 的“已取消订单自动退款”保留：最后一道兜底。
- 新增指标：
  - payment：`ticket.payment.close_order`，tag `result` =
    `closed / paid / no_payment / error`（`ORDERNOTEXIST` 计入 `closed`）；
  - order：`ticket.orders.cancel.skipped_paid`。
- `ticket.payment.close_order{result=error}` 持续出现意味着座位会被推迟释放，
  需要告警。

## 测试

payment-service：

- `PaymentCloseServiceTest`：无流水、SUCCESS、CLOSED/FAILED、INIT 关闭成功、
  `ORDERPAID`、`ORDERNOTEXIST`、其他 `WechatPayException` 七条分支；
- 验证 `markClosed` 条件更新未命中时重查状态。

order-service：

- 更新 `OrderServiceTest` 构造器，补 `PaymentClient` mock；
- 新增：close 先于 `markCancelled`、`PAID` 不取消、close 失败不取消、
  用户取消遇到 `PAID` 报错、`CLOSED` 正常取消；
- 现有 cancel 用例补 `closeOrder` 返回 `CLOSED`；
- `FallbackFactoryTest` 增加 `closeOrder` 返回 503。

## 上线顺序

先部署 payment-service（提供 `/internal/payment/close`），再部署 order-service。
反过来会让 order-service 的 close 调用 404，所有取消/超时关单都进入 fail-safe
重试，座位无法释放。

## 不做的事

- 不引入异步两阶段状态机；
- 不改微信 `timeExpire`；
- 不改退款流程和 `PaymentReconcileJob`。
