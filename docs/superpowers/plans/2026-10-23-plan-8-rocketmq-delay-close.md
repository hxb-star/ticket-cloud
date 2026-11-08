# ticket_cloud 计划 8：用 RocketMQ 5.x 接管订单超时关单

## 目标

把订单超时关单的「精确触发」从 Redisson 社区版 `RDelayedQueue` 换到 RocketMQ 5.x
定时消息，解决当前实现没有 ack、没有投递次数上限、没有死信队列的技术债。

**边界**：Kafka 完全不动。业务事件总线（`ticket.order.created` /
`ticket.payment.succeeded` / `ticket.order.cancelled`）和日志管道仍然走 Kafka。
RocketMQ 只承担 order-service 自己的定时关单触发。

## 版本与关键事实

| 项 | 值 | 说明 |
|---|---|---|
| Server | `apache/rocketmq:5.3.2` | NameServer 独立容器；broker + proxy 同容器（`mqbroker --enable-proxy`） |
| Client | `rocketmq-client-java:5.2.2` | 5.x gRPC、shaded jar，连 Proxy 而不是 broker |
| Topic | `ticket-order-timeout` | 必须是 `message.type=DELAY`；topic 名不能带点 |
| 消费组 | `ticket-order-timeout-consumer` | DLQ 为 `%DLQ%ticket-order-timeout-consumer` |
| 宿主端口 | 9876（NameServer）/ 18081（Proxy gRPC） | 8081 被 user-service 占用 |

定时消息用 `setDeliveryTimestamp(epochMilli)` 设置**绝对投递时间**；默认最大 24 小时；
投递语义是至少一次，可能重复。

## 代码结构

```
ticket-order-service/src/main/java/com/ticketcloud/order/
├── config/
│   ├── RocketMQProperties.java          # ticket.rocketmq.*，不加 @RefreshScope
│   ├── RocketMQProducerConfig.java      # ClientConfiguration + Producer
│   └── RocketMQConsumerConfig.java      # PushConsumer
├── messaging/
│   ├── OrderTimeoutPayload.java         # {orderNo, expireAtEpochMilli}
│   └── OrderTimeoutPublisher.java       # sendAsync + 指标；失败不抛异常
├── consumer/
│   └── OrderTimeoutMessageListener.java # cancel(orderNo, "TIMEOUT")；异常返回 FAILURE
└── service/
    ├── OrderService.java                # 第 ⑥ 步改为 publisher.schedule(orderNo, expireAt)
    └── OrderTimeoutService.java         # 扫表兜底保留
```

已删除：`OrderTimeoutQueue.java`、`OrderTimeoutConsumer.java`（Redisson 延迟队列实现）。

## 行为语义

| 场景 | 行为 |
|---|---|
| 下单成功 | `sendAsync` 投递定时消息；不阻塞请求，不压 Seata 全局事务 |
| 投递失败 | 记 error + `ticket_rocketmq_timeout_schedule_total{result="failure"}`，扫表兜底 |
| 消息到点 | `cancel()` 条件 UPDATE；`true`/`false` 都返回 `SUCCESS` |
| 处理异常 | 返回 `FAILURE`，RocketMQ 重试；超过 `retryMaxTimes` 进 DLQ |
| 消息提前到达 | 提前超过 2 秒则跳过，交给扫表，避免时钟偏差导致提前关单 |
| RocketMQ 不可用 | order-service 启动失败（PushConsumer 构造即连 Proxy）；这是刻意的 fail-fast |

## 基础设施

- `docker/.env`：`ROCKETMQ_IMAGE` / 端口 / topic / 消费组 / 重试次数。
- `docker/docker-compose.yml`：`rocketmq-namesrv` + `rocketmq` 两个 service，
  新增 `rocketmq-store` / `rocketmq-logs` / `rocketmq-namesrv-logs` 三个卷。
- `docker/rocketmq/broker.conf`：`autoCreateTopicEnable=false`、`timerWheelEnable=true`、
  `timerMaxDelaySec=86400`、`brokerIP1=127.0.0.1`（proxy 与 broker 同容器）。
- `docker/rocketmq/rmq-proxy.json`：`grpcServerPort=18081`，保证 Proxy 上报的端口
  与宿主映射一致。
- `scripts/start-infra.sh`：等 RocketMQ healthy 后幂等创建 DELAY topic，并设置消费组
  `retryMaxTimes=3`。
- `scripts/env-check.sh` / `status.sh` / `reset-data.sh`：端口、RocketMQ 状态、卷清单。

## 验证记录

### 1. 基础设施

**已执行，通过**（2026-10-23）：

```bash
./scripts/start-infra.sh
# tc-rocketmq / tc-rocketmq-namesrv 均 healthy
# topic ticket-order-timeout 创建成功，attributes={+message.type=DELAY}
# 消费组 ticket-order-timeout-consumer 创建成功，retryMaxTimes=3
```

过程中发现并修复两个真实问题：

1. **broker 启动即失败**：镜像默认以 uid 3000 运行，但命名卷挂载点归 root，
   无法创建 `/home/rocketmq/store` 与 `/home/rocketmq/logs/rocketmqlogs`，
   日志末尾表现为 `ScheduleMessageService.configFilePath` 的 NPE。
   修复：compose 里给两个 RocketMQ service 加 `user: "0:0"`（本地演练）。
2. **`mqadmin` 不在容器 PATH**：`docker exec tc-rocketmq mqadmin` 报 not found。
   修复：统一使用 `/home/rocketmq/rocketmq-5.3.2/bin/mqadmin`。
3. **Proxy 上报的 gRPC 端口与宿主映射不一致**：客户端连 18081，但 Proxy 默认
   `grpcServerPort=8081`；会话建立后客户端改用 8081，宿主机上没有这个端口，
   报 `Stream is already completed` / `Failed to fetch topics after 5 attempts`。
   修复：`docker/rocketmq/rmq-proxy.json` 设 `grpcServerPort=18081`，容器内监听 18081，
   映射 `18081:18081`，健康检查同步改成 18081。

`docker compose config -q` 通过（YAML / 变量插值 / 卷引用无误）。

### 2. 构建与单测

**已执行，通过**：

```bash
mvn -f pom.xml -pl ticket-order-service -am test
```

| 测试类 | 结果 |
|---|---|
| `OrderServiceTest` | 10 passed（含新的「定时消息投递时刻约为 15 分钟后」断言） |
| `OrderTimeoutMessageListenerTest` | 5 passed（正常关单、终态 ack、异常重试、提前到达跳过、坏消息进 DLQ） |
| `OrderTimeoutServiceTest` | 2 passed |
| `FallbackFactoryTest` | passed |
| 全仓库 `mvn test` | 无失败 |

另外用 `javap` 核实了 5.2.2 的客户端 API：`PushConsumer` 没有 `start()`（`build()` 即启动），
`Producer.sendAsync` 返回 `CompletableFuture<SendReceipt>`。

### 3. 定时关单

**已执行，通过**（2026-10-23）：

- Nacos `timeout-minutes=1`；订单 `20261023211701244971`，`expireAt=21:18:02`。
- 21:17:02 日志 `RocketMQ 延迟关单已投递 ... deliverAt=2026-10-23T13:18:01Z`。
- 21:17:13–21:17:54 仍为 `PENDING_PAYMENT`；21:18:04 变 `CANCELLED`。
- 21:18:02 监听器日志 `closed=true`。
- 座位 26 恢复 `status=0 / order_no=NULL`；账户 `balance=1000.00 / frozen=0.00`。
- `consumerProgress` 的 `Consume Diff Total = 0`（重试 topic 出现后）。

### 4. 幂等

**已执行**（通过 DLQ 重投路径）：同一订单已经被扫表置为 `CANCELLED` 后，
重投定时消息，监听器返回 `closed=false`，座位和余额没有二次变化。
定时消息与扫表的竞争由同一个条件 UPDATE 保证。

### 5. DLQ 与兜底

**已执行，通过**：

- 消费组临时 `retryMaxTimes=1`；订单到期前停 MySQL。
- 监听器失败两次（21:20:21、21:21:00），随后消息进入
  `%DLQ%ticket-order-timeout-consumer`。
- `queryMsgByKey` 按 orderNo 查到消息；`printMsg -d true` 打印出
  `{"orderNo":"20261023211850760911","expireAtEpochMilli":1792761590680}`。
- 重启 MySQL 后，21:21:47 扫表将订单置 `CANCELLED`。
- 用 `mqadmin sendMessage` 重投同一 body，监听器返回 `closed=false`，
  座位/余额无二次变化。
- 未单独执行「停 tc-rocketmq 下单」路径；扫表兜底已由 MySQL 中断场景覆盖。

### 6. Kafka 回归

**已执行，通过**：

```bash
./scripts/smoke-test.sh
```

预期：全绿；支付链路在 Zipkin 中仍完整。

## 死信队列处理

已落地：`scripts/dlq.sh`（check / list / show / replay / export）、
`status.sh` 的 DLQ 检查、Prometheus 告警 `RocketMQTimeoutConsumeFailure`、
Grafana 面板 `RocketMQ timeout messages`。

详见 [《RocketMQ 死信队列处理方案》](../specs/2026-10-23-rocketmq-dlq-handling.md)。

## 已知边界

- `cancel()` 内部吞掉 Feign 释放座位/解冻余额的失败；RocketMQ 重试只覆盖
  DB 异常与消息解析异常。补偿可靠性仍靠座位 TTL 和人工对账。
- RocketMQ 客户端是独立的 shaded 日志，应用 JSON 日志里看不到连接错误；
  排障看 `~/logs/rocketmq/rocketmq-client.log`。
- 单节点、无认证/TLS，仅本地演练用。
