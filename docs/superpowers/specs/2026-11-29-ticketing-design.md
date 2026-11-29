# 出票能力设计

## 背景

当前支付成功只把订单推进到 `PAID`（`PaymentSucceededConsumer` → `OrderService.markPaid`），
`COMPLETED` 在整个仓库没有任何写入路径；`notification-service` 在支付成功时就发
`TICKET_ISSUED`，但实际只写日志和 Redis，没有票。本设计补齐「出票」这个缺失环节。

设计约束（已确认）：

- 出票逻辑放在 **order-service**，不新增微服务
- **一座一票**，与现有 `order_item`（order_no + seat_id + price）一一对应
- 状态推进与票据插入在**同一个本地事务**内完成，`PENDING_PAYMENT → COMPLETED`
- 范围包含：票据查询接口、出票事件与通知改造、前端展示；不含验票核销
- 本地清库重来，不对历史 `PAID` 订单做回填

## 数据模型

`ticket_order` 库新增：

```sql
CREATE TABLE ticket (
  id          BIGINT PRIMARY KEY AUTO_INCREMENT,
  ticket_no   VARCHAR(32)  NOT NULL COMMENT '票号，随机生成，全局唯一',
  order_no    VARCHAR(32)  NOT NULL,
  user_id     BIGINT       NOT NULL COMMENT '冗余，我的票据免 join',
  schedule_id BIGINT       NOT NULL,
  seat_id     BIGINT       NOT NULL,
  price       DECIMAL(10,2) NOT NULL,
  status      VARCHAR(16)  NOT NULL DEFAULT 'VALID' COMMENT 'VALID/USED/REFUNDED',
  issued_at   DATETIME     NOT NULL,
  UNIQUE KEY uk_ticket_no (ticket_no),
  UNIQUE KEY uk_order_seat (order_no, seat_id),
  KEY idx_user (user_id),
  KEY idx_order (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='电子票';
```

- 票号：`T` + 16 位随机 hex（`UUID.randomUUID()` 去横线截取）。不从 `orderNo + seatId`
  派生——票据是凭证，避免可枚举。碰撞概率可忽略，退一步唯一键也会拦截。
- `uk_order_seat` 是幂等兜底：即使重复事件绕过状态判断，也插不出第二张票。
- 座位行列文案不落库：前端已有座位图缓存和 `seatLabel`（`useOrderView.ts`），
  出票时不做跨服务查询。
- `paid_at` 继续复用订单表现有字段，不新增到 ticket。

## 出票写入

新增 `TicketIssuer`（`@Component`，与 `OrderWriter` 同款模式——`@Transactional`
必须落在独立 bean 上，同类内部调用代理不生效）。

```java
@Transactional
public List<TicketEntity> completeAndIssue(String orderNo, LocalDateTime paidAt) {
    // 1. 条件 UPDATE：只对 PENDING_PAYMENT 生效。
    //    自定义 SQL（OrderMapper.complete），不用 Wrappers.lambdaUpdate()：
    //    后者构造时立即解析 lambda 列名，在纯 Mockito 单测里会抛 lambda cache 异常。
    if (orderMapper.complete(orderNo, paidAt) == 0) {
        return List.of();   // 已 COMPLETED / 已 CANCELLED / 不存在
    }

    // 2. 同事务写票：order_item 有几行就插几张
    OrderEntity order = orderMapper.findByOrderNo(orderNo);
    if (order == null) {
        throw new IllegalStateException("订单快照缺失，无法出票 orderNo=" + orderNo);
    }
    List<OrderItem> items = orderItemMapper.findByOrderNo(orderNo);
    if (items.isEmpty()) {
        throw new IllegalStateException("订单无明细，无法出票 orderNo=" + orderNo);
    }
    List<TicketEntity> tickets = new ArrayList<>(items.size());
    for (OrderItem item : items) {
        // ticket_no = "T" + 16 位 hex
        TicketEntity ticket = new TicketEntity(...);
        ticketMapper.insert(ticket);
        tickets.add(ticket);
    }
    return tickets;
}
```

`OrderMapper.complete` 的条件 SQL：

```java
@Update("UPDATE `order` SET status = 'COMPLETED', paid_at = #{paidAt} " +
        "WHERE order_no = #{orderNo} AND status = 'PENDING_PAYMENT'")
int complete(@Param("orderNo") String orderNo, @Param("paidAt") LocalDateTime paidAt);
```

返回值就是本次生成的票据列表：空列表表示未出票，非空表示出票成功。
`OrderService.completeAndIssue` 在 `TicketIssuer` 的事务提交返回后，用它组装并发布
`ticket.tickets.issued`，消费者只需判断返回值是否为空。

行为要点：

| 场景 | 结果 |
|---|---|
| 首次支付事件 | 状态 `PENDING_PAYMENT → COMPLETED`，插入 N 张 `VALID` 票，返回非空列表 |
| 重复支付事件 | 条件 UPDATE 命中 0 行，返回空列表，不插票 |
| 订单已取消 | 条件 UPDATE 命中 0 行，返回空列表，由消费者走退款分支 |
| 插票失败 | 整个事务回滚，订单回到 `PENDING_PAYMENT`，异常抛给 Kafka 重试 |
| `order_item` 为空 | 抛异常回滚并进重试/DLT——宁可不结算，也不产生「COMPLETED 但没票」 |

`PAID` 不再被新流程写入，但保留常量与读取兼容：`PaymentSucceededConsumer.isSettled`
和 `SeatReclaimService` 已经同时识别 `PAID` / `COMPLETED`。删除 `OrderService.markPaid`。

## 事件与通知

出票事务提交后，`OrderService` 发布新 topic `ticket.tickets.issued`：

```json
{
  "event": "TICKETS_ISSUED",
  "orderNo": "...",
  "userId": 1,
  "scheduleId": 8,
  "ticketNos": ["T..."],
  "seatIds": [12],
  "issuedAt": "..."
}
```

- 沿用现有「事件发不出去只记日志」策略（`OrderService.publish`）：票据落库是权威，
  通知是尽力而为，不让通知失败回滚已结算的订单。
- `notification-service` 的 `onPaymentSucceeded` 改为订阅 `ticket.tickets.issued`，
  通知类型仍为 `TICKET_ISSUED`，payload 带真实票号；幂等键
  `notify:dedupe:TICKET_ISSUED:{orderNo}` 不变。
- DLT 由现有 `DeadLetterPublishingRecoverer` 自动派生为 `ticket.tickets.issued.DLT`；
  topic 本身在 order-service 增加 `NewTopic` 声明（与 payment-service 的
  `KafkaTopicConfig` 做法一致）。

## 查询接口

`TicketController`（`@RequestMapping("/api/order")`），网关已路由 `/api/order/**`，无需改动：

| 接口 | 行为 |
|---|---|
| `GET /api/order/tickets/my` | 当前用户全部票据，按 `issued_at` 倒序 |
| `GET /api/order/{orderNo}/tickets` | 指定订单的票据；先复用 `OrderService.getByOrderNo` 做存在性与归属校验 |

`TicketResponse`：`ticketNo / orderNo / scheduleId / seatId / price / status / issuedAt`。

不扩展 `OrderResponse`：`GET /api/order/my` 若带票据会对每个订单查一次票据，变成 N+1；
详情页按需单独拉取。字面量 `tickets` 会被 Spring 优先于 `{orderNo}` 匹配，无路由冲突。

## 前端

1. `src/api/tickets.ts`：`getMyTickets()`、`getOrderTickets(orderNo)`
2. `src/types/api.ts`：新增 `TicketResponse`、`TicketStatus`
3. 新增 `src/views/ticket/TicketListView.vue`：平铺卡片网格（`TicketCard`）展示影片、场次、座位、票号；
   每张票渲染二维码（`qrcode` 已在依赖中，`PaymentView.vue` 已有用法），内容为 `ticketNo`
4. `OrderDetailView.vue`：`status === 'COMPLETED'` 时展示「电子票」区块（`TicketCard`：票号 + 二维码）
5. 路由新增 `/tickets`（`name: 'ticket-list'`），布局导航加入口
6. `src/utils/status.ts`：`COMPLETED` 标签改为「已出票」并补 hint；同步调整
   `OrderStatusSteps.vue` 第三步标题与 `OrderListView.vue` 的 tabs

## 可观测与测试

- 指标 `ticket.tickets.issued`：按成功出票张数累加
- 失败路径不吞异常：日志 + Kafka 重试 + DLT 告警
- 单测：
  - `TicketIssuerTest`：正常出 N 张票并置 COMPLETED；重复调用返回空列表且不插票；
    已取消订单返回空列表；`order_item` 为空抛异常
  - `PaymentSucceededConsumerTest`：改用 `completeAndIssue` mock，覆盖成功、重复事件 ack、
    已取消失败退款三条路径
  - `NotificationConsumerTest`：topic 改为 `ticket.tickets.issued`
- 前端验证：`npm run typecheck`、`npm run build`

## 文档与迁移

- `docker/init-sql/05-ticket-order.sql` 增加 `ticket` 建表语句
- 更新 `2026-10-14-ticket-cloud-design.md`：状态机改为
  `PENDING_PAYMENT ──支付成功（同事务出票）──> COMPLETED`，注明 `PAID` 为历史兼容状态；
  5.2 流程图补出票写入与 `ticket.tickets.issued`
- 本地开发直接重建数据卷（`docker compose down -v` 后重新初始化），不做历史数据回填

## 不做的事

- 验票核销（`VALID → USED`）与票据作废/退款
- 已支付订单的退票入口
- 历史 `PAID` 订单回填
- 将出票拆成独立的 ticket-service 或异步两阶段
