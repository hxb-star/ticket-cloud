# 用户主动取消订单

## 背景

`OrderService.cancel(orderNo, reason)` 已实现完整的取消逻辑（条件 UPDATE、释放座位、解冻余额、outbox 补偿、事件），
但目前只有超时关单会调用它，用户没有取消入口（见 `docs/演练手册.md` 已知限制）。
本设计补一个带归属校验的用户接口，并在前端列表页、详情页提供取消按钮。

## 后端

### `OrderService.cancelByUser(Long userId, String orderNo)`

用户取消的安全入口，只做校验，业务动作委托给现有 `cancel(orderNo, "USER")`：

| 情况 | 结果 |
|------|------|
| 订单不存在 | `NOT_FOUND` "订单不存在" |
| `userId` 不匹配 | `FORBIDDEN` "无权操作该订单" |
| 状态为 `PAID` / `PAID_UNSETTLED` / `COMPLETED` / `REFUNDED` | `BAD_REQUEST` "订单已支付或已完成，无法取消" |
| 状态已是 `CANCELLED` | `BAD_REQUEST` "订单已取消" |
| 校验通过但 `cancel()` 返回 false（被并发支付/超时抢先） | `BAD_REQUEST` "订单状态已变更，请刷新后重试" |
| 成功 | 无返回值，订单已关闭 |

`cancel()` 内部的条件 UPDATE 只对 `PENDING_PAYMENT` 生效，所以「校验之后状态被改」的竞态不会造成重复释放座位或重复解冻。
释放座位/解冻失败的兜底沿用 outbox，不在同步接口里等待。

### `POST /api/order/{orderNo}/cancel`

`OrderController` 新增，`userId` 取自 `UserContext.requireUserId`，返回 `Result<Void>`。
网关已按 `/api/order/**` 路由，无需改动。

## 前端

1. `api/orders.ts`：`cancelOrder(orderNo)` → `POST /order/{orderNo}/cancel`
2. `composables/useCancelOrder.ts`：确认弹窗（"取消后座位将立即释放，且不可恢复"）、请求、成功提示、`canceling` 状态；取消弹窗不算错误
3. `OrderCard.vue`：待支付时显示「取消订单」，`emit('cancel')`；`OrderListView` 调用 composable 并刷新
4. `OrderDetailView.vue`：待支付操作区加「取消订单」，成功后 `refresh()` 原地显示已取消

## 测试与验证

- `OrderServiceTest`：成功、不存在、越权、已支付、已取消、`cancel()` 返回 false 六个用例
- 前端：`npm run typecheck`、`npm run build`
- 文档：删除 `docs/演练手册.md` 中「后端没有用户取消接口」的已知限制

## 不做的事

- 不改支付/超时关单逻辑
- 不增加退款（已支付订单取消仍走人工退款/DLT 流程）
- 不引入新的结果码
