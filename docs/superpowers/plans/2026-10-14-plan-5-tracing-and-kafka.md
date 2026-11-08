# ticket_cloud 计划 5：链路追踪与 Kafka 可靠性 实现计划

> **历史记录（2026-10-23）：** 本计划的「延迟关单」部分已被
> [plan 8](2026-10-23-plan-8-rocketmq-delay-close.md) 取代。
> `RReliableQueue` 是 Redisson PRO 功能，社区版不可用；现在由 RocketMQ 定时消息
> 负责精确触发，扫表仍保留为兜底。Kafka 相关章节仍然有效。

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:subagent-driven-development（推荐）或 superpowers:executing-plans 逐任务实现此计划。步骤使用复选框（`- [x]`）语法来跟踪进度。

**目标：** 让一次请求在 7 个服务和 Kafka 之间始终带着同一个 traceId；让 Kafka 消费具备「幂等、手动确认、死信队列」这三项生产要求；用 Redisson 的可靠队列做精确的订单超时触发。

**架构：** tracing 用 Micrometer Tracing + Brave 上报 Zipkin，通过 W3C/B3 头在 HTTP 和 Kafka 消息头之间传递。Kafka 侧改为手动 ack + `DefaultErrorHandler` 自动重试并投递到 `.DLT` 主题。超时关单从「只有定时扫表」升级为「`RReliableQueue` 精确延迟 + 扫表兜底」。

**技术栈：** micrometer-tracing 1.5.12 / zipkin-reporter 3.5.3（均由 Spring Boot 3.5.16 的 BOM 管理，不写版本号）/ spring-kafka / Redisson 3.52.0

**依据规格：** `docs/superpowers/specs/2026-10-14-ticket-cloud-design.md`

**前置：**
- 计划 1–4 已完成
- Docker Desktop 运行中，7 个中间件 Up（Zipkin 在 9411）
- 7 个微服务在运行（8080–8083、8085–8087）

---

## 已核实的版本与配置事实

| 事实 | 结论 |
|---|---|
| `micrometer-tracing` 版本 | **由 Boot 3.5.16 BOM 管理 = 1.5.12**，不写版本 |
| `zipkin-reporter` 版本 | **由 Boot BOM 管理 = 3.5.3**，不写版本 |
| 采样率默认值 | `management.tracing.sampling.probability` 默认 **0.1** —— dev 环境必须显式改成 1.0，否则只能看到 10% 的链路 |
| Zipkin 上报地址 | `management.zipkin.tracing.endpoint`，默认 `http://localhost:9411/api/v2/spans` |
| Kafka 观测开关 | `spring.kafka.template.observation-enabled` 与 `spring.kafka.listener.observation-enabled`，**默认都是 false** |
| 手工 ack 模式 | `spring.kafka.listener.ack-mode: manual_immediate` |
| ~~`RReliableQueue`~~ | ❌ **PRO 功能**。社区版 3.52.0 的 `getReliableQueue()` 抛 `UnsupportedOperationException`。实际用 `RDelayedQueue` + `RBlockingQueue`，见「实施记录」 |

**注意**：本项目有 **7 个** Spring Boot 应用（gateway、user、movie、seat、order、payment、notification），不是 8 个。

---

## 任务 1：链路追踪接入

**文件：** 7 个服务的 `pom.xml` 与 `application.yml`

- 修改：`ticket-{gateway,user-service,movie-service,seat-service,order-service,payment-service,notification-service}/pom.xml`
- 修改：7 个服务的 `application.yml`

### 追踪是怎么跨服务传下去的

- **HTTP**：Brave 会把 trace 上下文注入 `b3` 请求头（或 W3C 的 `traceparent`），下游的 `TracingClientHttpRequestInterceptor` 自动解析。
- **Kafka**：生产方把 trace 上下文写进消息头，消费方从消息头恢复——**前提是两个 `observation-enabled` 都打开**。默认关闭，这是最容易漏的一处。
- **Feign**：OpenFeign 的拦截器由 Micrometer 自动装配，不需要自己写。`ticket-common` 里那个 `FeignTraceInterceptor` 只负责 `X-User-Id`，和 trace 无关。

- [x] **步骤 1：给 7 个服务加依赖**

在每个服务的 `<dependencies>` 里加：

```xml
    <!-- 链路追踪。版本由 Spring Boot BOM 管理，不写版本号。 -->
    <dependency>
      <groupId>io.micrometer</groupId>
      <artifactId>micrometer-tracing-bridge-brave</artifactId>
    </dependency>
    <dependency>
      <groupId>io.zipkin.reporter2</groupId>
      <artifactId>zipkin-reporter-brave</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-actuator</artifactId>
    </dependency>
```

**不要**引 `spring-cloud-starter-sleuth`——它在 Spring Cloud 2022 起已被移除，本项目用的是它的继任者。

- [x] **步骤 2：7 个服务的 application.yml 加追踪配置**

在每个服务的 `application.yml` 末尾加：

```yaml
management:
  tracing:
    # 默认是 0.1 —— 不改成 1.0 的话，只有 10% 的请求会被采样，
    # 调试时会以为「链路断了」，其实是没采到。
    sampling:
      probability: 1.0
  zipkin:
    tracing:
      endpoint: http://127.0.0.1:9411/api/v2/spans
```

**order / payment / notification 三个服务**（有 Kafka 的）再加：

```yaml
spring:
  kafka:
    template:
      observation-enabled: true
    listener:
      observation-enabled: true
```

**这三个开关默认都是 false**，漏了的话 HTTP 链路是通的，但一到 Kafka 就断——Zipkin 里会看到两个互不相关的 trace。

- [x] **步骤 3：重建并重启全部服务**

```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -q clean install -DskipTests
```

按顺序重启 7 个服务。每个服务的启动日志里应该出现类似：

```
INFO ... [ticket-gateway] ... 
```

（如果配置了 `spring.application.name`，Brave 会用它作为 service name。）

- [x] **步骤 4：验证 traceId 贯穿**

```bash
TOKEN=$(curl -s -X POST http://127.0.0.1:8080/api/user/login \
  -H "Content-Type: application/json" -d '{"username":"alice","password":"123456"}' \
  | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')

# 发起一次会跨多个服务的请求（查订单列表只跨 gateway+order，下单会跨 4 个）
curl -s http://127.0.0.1:8080/api/order/my -H "Authorization: Bearer $TOKEN" > /dev/null
sleep 2

# 从 Zipkin API 查最近的链路
curl -s "http://127.0.0.1:9411/api/v2/traces?serviceName=ticket-gateway&limit=1" | head -c 600
```

预期：返回的 JSON 数组里有 trace，每个 span 带 `traceId`、`name`、`localEndpoint.serviceName`。

**更方便的方式**：浏览器打开 `http://127.0.0.1:9411/`，选 `ticket-gateway`，点 "Find Traces"，能看到请求经过的每个服务。

- [x] **步骤 5：验证日志里的 traceId**

`ticket-common` 的 `logback-spring.xml` 已经在控制台格式里写了 `[%X{traceId:-}]`。发起一次请求后看某个服务的日志：

```bash
grep -a "traceId" /tmp/order.log | tail -3
```

预期：控制台的方括号里应该出现一个 32 位的十六进制 traceId（而不是空的 `[]`）。

**如果全是空的 `[]`**：说明 MDC 里没有 traceId。检查：① 依赖是否真的进来了（`mvn dependency:tree | grep tracing`）；② `management.tracing.enabled` 是否被关掉（默认 true）。

- [x] **步骤 6：验证 Kafka 链路不断**

下单 → 支付，然后去 Zipkin 按 `ticket-payment-service` 查：

```bash
curl -s "http://127.0.0.1:9411/api/v2/traces?serviceName=ticket-payment-service&limit=1" | head -c 400
```

预期：payment 的 trace 里包含向 `ticket.payment.succeeded` 发送消息的 span，**并且** order / notification 消费这条消息的 span 共享同一个 traceId。

**如果消费端的 span 是另一个 trace**：说明 `spring.kafka.listener.observation-enabled` 没开，或者消费方没有从消息头恢复上下文。

- [x] **步骤 7：Commit**

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-*/pom.xml ticket-*/src/main/resources/application.yml
git commit -m "feat(observability): add Micrometer Tracing with Zipkin"
```

---

## 任务 2：Kafka 可靠性（手动 ack + 死信队列 + 幂等消费）

**文件：**
- 修改：`ticket-order-service/.../consumer/PaymentSucceededConsumer.java`
- 修改：`ticket-notification-service/.../consumer/NotificationConsumer.java`
- 创建：`ticket-order-service/.../config/KafkaErrorHandlingConfig.java`
- 创建：`ticket-notification-service/.../config/KafkaErrorHandlingConfig.java`
- 修改：两个服务的 `application.yml`（ack-mode）
- 测试：`ticket-notification-service/.../consumer/NotificationConsumerTest.java`（补幂等用例）

### 三件事各自解决什么

| 措施 | 解决的问题 | 不做的后果 |
|---|---|---|
| **手动 ack** | 「业务处理成功」与「offset 提交」对齐 | 自动 ack 是「拿到就提交」，处理失败的消息就永久丢了 |
| **死信队列** | 反复失败的消息不阻塞整个分区 | 一条毒消息会让分区卡住，后面的消息永远消费不到 |
| **幂等消费** | Kafka 是至少一次投递，同一条消息可能来多次 | 用户收到两条「出票成功」 |

- [x] **步骤 1：两个服务打开手动 ack**

在 order-service 和 notification-service 的 `application.yml` 的 `spring.kafka.listener` 下加（**注意不是 `consumer` 下**）：

```yaml
spring:
  kafka:
    listener:
      # manual_immediate：监听器处理完才提交 offset。
      # 默认的 batch 模式是「拉一批、提交上一批」，失败时会丢消息。
      ack-mode: manual_immediate
```

**这个键的位置已经从配置元数据核实过：`spring.kafka.listener.ack-mode`。**
写到 `spring.kafka.consumer.ack-mode` 下不会报错（Spring Boot 会忽略未知属性），但完全不生效——排查时会以为「手动 ack 没起作用」，其实是配置没绑上。

- [x] **步骤 2：两个服务各加一个错误处理器**

创建 `ticket-order-service/src/main/java/com/ticketcloud/order/config/KafkaErrorHandlingConfig.java`：

```java
package com.ticketcloud.order.config;

import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * 消费失败的重试与死信。
 *
 * 行为：监听器抛异常 → 重试 2 次（间隔 1 秒）→ 仍失败则把原始消息
 * 投递到 `<原topic>.DLT`，然后提交 offset。分区不会被阻塞。
 *
 * 不配这个的话，Spring Kafka 的默认行为是无限重试 —— 一条毒消息
 * 会让整个分区卡死，后面的正常消息全部消费不到。
 */
@Configuration
public class KafkaErrorHandlingConfig {

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                template,
                (record, ex) -> new TopicPartition(record.topic() + ".DLT", record.partition()));

        // FixedBackOff(间隔毫秒, 重试次数)：2 次重试 + 首次处理 = 一共尝试 3 次
        return new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 2L));
    }
}
```

notification-service 的版本一模一样，只改 package 为 `com.ticketcloud.notification.config`。

**DLT 主题命名规则**：`原主题 + ".DLT"`。本项目开启 `KAFKA_AUTO_CREATE_TOPICS_ENABLE=true`，所以主题会自动创建；生产环境应提前建好并配置保留策略。

- [x] **步骤 3：改造 order 的支付消费者**

修改 `ticket-order-service/.../consumer/PaymentSucceededConsumer.java`：

```java
    @KafkaListener(topics = "ticket.payment.succeeded", groupId = "order-service-payment-group")
    public void onPaymentSucceeded(String payload, Acknowledgment ack) throws Exception {
        PaymentSucceededEvent event = objectMapper.readValue(payload, PaymentSucceededEvent.class);

        // 幂等：markPaid 用条件 UPDATE，只有第一次会返回 true
        boolean changed = orderService.markPaid(event.getOrderNo(), LocalDateTime.now());
        if (!changed) {
            log.info("重复或过期的支付事件，跳过 orderNo={}", event.getOrderNo());
            ack.acknowledge();          // 这是「已经处理过」，不是失败，必须 ack
            return;
        }

        try {
            accountClient.deduct(Map.of("userId", event.getUserId(), "amount", event.getAmount()));
            log.info("订单已支付并完成扣款 orderNo={}", event.getOrderNo());
            ack.acknowledge();
        } catch (RuntimeException e) {
            // 订单已经是 PAID、扣款却失败 —— 不 ack，让错误处理器重试；
            // 重试仍失败会进 DLT，需要人工对账。
            log.error("订单已 PAID 但扣款失败，将重试 orderNo={}", event.getOrderNo(), e);
            throw e;
        }
    }
```

加导入：`org.springframework.kafka.support.Acknowledgment`。

**关键点**：重复消息要 **ack**（它不是失败），扣款失败要 **不 ack 且抛出**（让错误处理器介入）。把这两者搞反，要么消息无限重投，要么失败被静默吞掉。

- [x] **步骤 4：改造 notification 的消费者（顺手加幂等）**

修改 `ticket-notification-service/.../consumer/NotificationConsumer.java`：

```java
    @KafkaListener(topics = "ticket.order.created", groupId = "notification-service-group")
    public void onOrderCreated(String payload, Acknowledgment ack) throws Exception {
        handle("ORDER_CREATED", payload);
        ack.acknowledge();
    }

    @KafkaListener(topics = "ticket.payment.succeeded", groupId = "notification-service-group")
    public void onPaymentSucceeded(String payload, Acknowledgment ack) throws Exception {
        handle("TICKET_ISSUED", payload);
        ack.acknowledge();
    }

    @KafkaListener(topics = "ticket.order.cancelled", groupId = "notification-service-group")
    public void onOrderCancelled(String payload, Acknowledgment ack) throws Exception {
        handle("ORDER_CANCELLED", payload);
        ack.acknowledge();
    }

    /**
     * 幂等键 = 事件类型 + orderNo。同一个订单的同一种通知只发一次。
     *
     * 用 RBucket.trySet(value, ttl, unit) —— 对应 Redis 的 SET NX PX，原子。
     * TTL 设 24 小时：足够覆盖 Kafka 的重投窗口，又不会让 key 无限堆积。
     */
    private void handle(String type, String payload) throws Exception {
        Map<String, Object> event = objectMapper.readValue(payload, MAP_TYPE);
        String orderNo = String.valueOf(event.get("orderNo"));

        RBucket<String> seen = redisson.getBucket("notify:dedupe:" + type + ":" + orderNo);
        if (!seen.trySet("1", 24, TimeUnit.HOURS)) {
            log.info("重复通知已跳过 type={} orderNo={}", type, orderNo);
            return;
        }

        log.info("【通知】{} orderNo={} payload={}", type, orderNo, event);
        RList<String> list = redisson.getList("notification:log");
        list.add(LocalDateTime.now() + " " + type + " " + event);
        while (list.size() > KEEP_LAST) {
            list.remove(0);
        }
    }
```

加导入：`org.springframework.kafka.support.Acknowledgment`、`org.redisson.api.RBucket`、`java.util.concurrent.TimeUnit`。

- [x] **步骤 5：更新测试**

`NotificationConsumerTest` 里原来的调用只传 payload，现在要传 `Acknowledgment`。改成：

```java
    @Test
    void order_created_is_written_to_notification_log() throws Exception {
        RedissonClient redisson = mock(RedissonClient.class);
        @SuppressWarnings("unchecked")
        RList<String> list = mock(RList.class);
        @SuppressWarnings("unchecked")
        RBucket<String> bucket = mock(RBucket.class);

        when(redisson.<String>getList("notification:log")).thenReturn(list);
        when(redisson.<String>getBucket("notify:dedupe:ORDER_CREATED:N1")).thenReturn(bucket);
        when(bucket.trySet(eq("1"), eq(24L), eq(TimeUnit.HOURS))).thenReturn(true);
        when(list.size()).thenReturn(1);

        new NotificationConsumer(redisson, new ObjectMapper())
                .onOrderCreated("{\"orderNo\":\"N1\"}", mock(Acknowledgment.class));

        verify(list).add(anyString());
    }

    @Test
    void duplicate_event_is_skipped_and_still_acked() throws Exception {
        RedissonClient redisson = mock(RedissonClient.class);
        @SuppressWarnings("unchecked")
        RBucket<String> bucket = mock(RBucket.class);
        when(redisson.<String>getBucket("notify:dedupe:TICKET_ISSUED:N2")).thenReturn(bucket);
        // trySet 返回 false = 已经处理过
        when(bucket.trySet(anyString(), anyLong(), any(TimeUnit.class))).thenReturn(false);

        Acknowledgment ack = mock(Acknowledgment.class);
        new NotificationConsumer(redisson, new ObjectMapper())
                .onPaymentSucceeded("{\"orderNo\":\"N2\"}", ack);

        // 重复消息不是失败，必须 ack，否则会被无限重投
        verify(ack).acknowledge();
        verify(redisson, never()).<String>getList("notification:log");
    }
```

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-notification-service,ticket-order-service test
```
预期：PASS。

- [x] **步骤 6：验证死信队列真的工作**

**制造一条毒消息**（往 order 消费的主题里发一条无法反序列化的内容）：

```bash
docker exec tc-kafka /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server 127.0.0.1:9092 --topic ticket.payment.succeeded <<< 'this-is-not-json'
```

等约 5 秒（重试 2 次 × 1 秒 + 处理时间），然后：

```bash
docker exec tc-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server 127.0.0.1:9092 --list | grep DLT
docker exec tc-kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server 127.0.0.1:9092 --topic ticket.payment.succeeded.DLT \
  --from-beginning --max-messages 1 --timeout-ms 5000
```

预期：
- 主题列表里出现 `ticket.payment.succeeded.DLT`
- 能从 DLT 里读出那条 `this-is-not-json`

**关键观察**：这个分区的后续消息没有被阻塞——再发一条正常的支付成功事件，order 仍能正常消费。

- [x] **步骤 7：验证幂等消费**

往 `ticket.order.created` 发两条**完全相同**的消息，看 notification 只记录一条：

```bash
MSG='{"event":"ORDER_CREATED","orderNo":"IDEMPOTENT-TEST-1","userId":1}'
for i in 1 2; do
  echo "$MSG" | docker exec -i tc-kafka /opt/kafka/bin/kafka-console-producer.sh \
    --bootstrap-server 127.0.0.1:9092 --topic ticket.order.created
done
sleep 3
docker exec tc-redis redis-cli lrange notification:log 0 -1 | grep -c "IDEMPOTENT-TEST-1"
```

预期：`1`（而不是 2）。

- [x] **步骤 8：Commit**

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-order-service/ ticket-notification-service/
git commit -m "feat(kafka): add manual ack, dead letter queue and idempotent consumption"
```

---

## 任务 3：延迟关单

> ⚠ **本节最初的代码是错的**：`RReliableQueue` 是 Redisson PRO 功能，社区版不可用
> （实测启动即抛 `UnsupportedOperationException`）。实际实现改用 `RDelayedQueue` +
> `RBlockingQueue`，完整说明见文末「实施记录」。下面保留原始设计以便对照，
> **不要照抄步骤 1 / 步骤 3 的代码**。

**文件：**
- 创建：`ticket-order-service/.../service/OrderTimeoutQueue.java`
- 修改：`ticket-order-service/.../service/OrderService.java`（下单成功后投递延迟消息）
- 创建：`ticket-order-service/.../service/OrderTimeoutConsumer.java`
- 测试：`ticket-order-service/.../service/OrderTimeoutConsumerTest.java`

### 为什么还要这一层

计划 3 只有定时扫表：精度取决于扫描间隔（30 秒），订单量大时扫表压力也大。

`RReliableQueue` 提供：
- **按消息的精确延迟**（`MessageArgs.delay`）
- **手动 ack**：处理成功才移除，失败会被重新投递
- **投递次数上限 + 死信队列**：反复失败的消息不会无限循环

保留扫表作为兜底：Redis 丢数据、服务重启期间队列不可用等情况仍然要靠它。

- [x] **步骤 1：编写队列封装**

创建 `ticket-order-service/src/main/java/com/ticketcloud/order/service/OrderTimeoutQueue.java`：

```java
package com.ticketcloud.order.service;

import org.redisson.api.RReliableQueue;
import org.redisson.api.RedissonClient;
import org.redisson.api.queue.QueueAddArgs;
import org.redisson.api.queue.QueueConfig;
import org.redisson.api.MessageArgs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 订单超时的延迟队列。
 *
 * 配置只在队列【首次创建】时生效（setConfigIfAbsent）。
 * 改配置后要重新验证，不要以为改了就一定生效。
 */
@Component
public class OrderTimeoutQueue {

    private static final Logger log = LoggerFactory.getLogger(OrderTimeoutQueue.class);

    public static final String QUEUE_NAME = "order:timeout";
    private static final String DLQ_NAME = "order:timeout:DLQ";

    private final RReliableQueue<String> queue;

    public OrderTimeoutQueue(RedissonClient redisson) {
        this.queue = redisson.getReliableQueue(QUEUE_NAME);

        // 队列不存在时才应用；已存在则忽略。
        queue.setConfigIfAbsent(QueueConfig.defaults()
                .deliveryLimit(3)                          // 最多投递 3 次，超过进 DLQ
                .visibility(Duration.ofSeconds(30))        // 未 ack 的消息 30 秒后重新可见
                .deadLetterQueueName(DLQ_NAME));

        log.info("Order timeout queue ready: {}", QUEUE_NAME);
    }

    /** 下单成功后调用。消息在 delay 之后才对消费者可见。 */
    public void schedule(String orderNo, Duration delay) {
        queue.add(QueueAddArgs.messages(
                MessageArgs.payload(orderNo).delay(delay)));
        log.info("已投递延迟关单 orderNo={} delay={}", orderNo, delay);
    }

    public RReliableQueue<String> raw() {
        return queue;
    }
}
```

- [x] **步骤 2：下单成功后投递延迟消息**

在 `OrderService.doCreate()` 里、发布 `ORDER_CREATED` 事件之后加：

```java
        // 延迟关单：到点后由 OrderTimeoutConsumer 取出处理。
        // 这是【精确触发】，定时扫表是兜底 —— 两者互补。
        orderTimeoutQueue.schedule(order.getOrderNo(),
                Duration.ofMinutes(props.getTimeoutMinutes()));
```

构造器注入 `OrderTimeoutQueue orderTimeoutQueue`（加字段与参数）。

- [x] **步骤 3：编写消费者**

创建 `ticket-order-service/src/main/java/com/ticketcloud/order/service/OrderTimeoutConsumer.java`：

```java
package com.ticketcloud.order.service;

import org.redisson.api.Message;
import org.redisson.api.RReliableQueue;
import org.redisson.api.queue.AcknowledgeMode;
import org.redisson.api.queue.QueueAckArgs;
import org.redisson.api.queue.QueuePollArgs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 从可靠队列取到期的关单任务。
 *
 * 每 5 秒拉一次，一次最多 20 条。
 * - 处理成功 → acknowledge
 * - 处理失败 → 不 ack，消息在 visibility（30 秒）后重新可见；
 *   超过 deliveryLimit（3 次）进 DLQ
 *
 * 为什么用轮询而不是阻塞消费：RReliableQueue 没有 Spring 那样的推送式监听器，
 * 用 @Scheduled 轮询最简单，且不会长期占着线程。
 */
@Component
public class OrderTimeoutConsumer {

    private static final Logger log = LoggerFactory.getLogger(OrderTimeoutConsumer.class);

    private final OrderTimeoutQueue timeoutQueue;
    private final OrderService orderService;

    public OrderTimeoutConsumer(OrderTimeoutQueue timeoutQueue, OrderService orderService) {
        this.timeoutQueue = timeoutQueue;
        this.orderService = orderService;
    }

    @Scheduled(fixedDelay = 5000)
    public void consume() {
        RReliableQueue<String> queue = timeoutQueue.raw();
        List<Message<String>> messages = queue.pollMany(
                QueuePollArgs.defaults()
                        .count(20)
                        .acknowledgeMode(AcknowledgeMode.MANUAL));

        for (Message<String> message : messages) {
            String orderNo = message.getPayload();
            try {
                boolean closed = orderService.cancel(orderNo, "TIMEOUT");
                log.info("延迟关单处理完成 orderNo={} closed={}", orderNo, closed);
                queue.acknowledge(QueueAckArgs.ids(message.getId()));
            } catch (Exception e) {
                // 不 ack：visibility 到期后会重新投递，超过 deliveryLimit 进 DLQ
                log.error("延迟关单失败，稍后重试 orderNo={}", orderNo, e);
            }
        }
    }
}
```

- [x] **步骤 4：更新 OrderService 的构造器与测试**

`OrderService` 构造器多一个 `OrderTimeoutQueue` 参数。`OrderServiceTest` 里**有两处**构造 `OrderService`（`setUp()` 和 `chaos_switch_throws_after_seat_lock`），两处都要改：

```java
        OrderTimeoutQueue timeoutQueue = mock(OrderTimeoutQueue.class);
        orderService = new OrderService(orderMapper, seatClient, accountClient, movieClient,
                redisson, kafka, new ObjectMapper(), props, chaos, orderWriter, timeoutQueue);
```

混沌测试里：

```java
        OrderTimeoutQueue timeoutQueue = mock(OrderTimeoutQueue.class);
        OrderService withChaos = new OrderService(orderMapper, seatClient, accountClient,
                movieClient, redisson, kafka, new ObjectMapper(),
                new OrderProperties(), chaos, writer, timeoutQueue);
```

还需要加 `import com.ticketcloud.order.service.OrderTimeoutQueue;`（同包，可省）和 `import java.time.Duration;`。

并加一个测试：

```java
    @Test
    void create_schedules_delayed_close_after_success() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(Result.success());
        when(accountClient.freeze(any())).thenReturn(Result.success());

        orderService.create(1L, request());

        verify(timeoutQueue).schedule(anyString(), eq(Duration.ofMinutes(15)));
    }
```

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-order-service test
```
预期：PASS。

- [x] **步骤 5：验证延迟队列真的工作**

把超时时间临时改成 **1 分钟**（`ticket.order.timeout-minutes: 1`），重启 order-service，然后下单：

```bash
TOKEN=$(curl -s -X POST http://127.0.0.1:8080/api/user/login \
  -H "Content-Type: application/json" -d '{"username":"bob","password":"123456"}' \
  | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
curl -s -X POST http://127.0.0.1:8080/api/order \
  -H "Content-Type: application/json" -H "Authorization: Bearer $TOKEN" \
  -d '{"scheduleId":1,"seatIds":[31,25]}'
```

记下订单号，然后立刻看 Redis 队列：

```bash
docker exec tc-redis redis-cli keys "order:timeout*"
```

预期：能看到 `order:timeout` 相关的 key（zset + list）。

**等 1 分半**，再看：

```bash
# 订单应已 CANCELLED
curl -s http://127.0.0.1:8085/api/order/<订单号> -H "X-User-Id: 2"
# 座位应已释放
docker exec tc-mysql mysql -uroot -proot -N -e \
  "SELECT id,status,IFNULL(order_no,'NULL') FROM ticket_seat.seat WHERE id IN (31,25);"
# 余额应已解冻
curl -s http://127.0.0.1:8081/api/account/2
```

预期：订单 `CANCELLED`、座位 `status=0`、余额回到冻结前的值。

**注意**：定时扫表也在跑（每 30 秒），所以即使延迟队列没生效，订单也会被扫表关掉。要区分是谁关的，看 order-service 日志：
- `延迟关单处理完成` → 队列
- `超时关单` → 扫表

- [x] **步骤 6：恢复超时时间并 Commit**

把 `timeout-minutes` 改回 15，重启。

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-order-service/
git commit -m "feat(order): add redundant queue based delayed order timeout"
```

---

## 实施记录（2026-10-17 执行）

### 与计划不同的两处（都已实测确认）

**1. Feign 调用需要单独引 `feign-micrometer`**

只加 `micrometer-tracing-bridge-brave` 时，HTTP 链路到了 order-service 就断了：
Zipkin 里只有 gateway 和 order，movie/seat/user 三个下游服务是**另外的 trace**。

根因：`spring-cloud-openfeign-core` 里的 `FeignClientsConfiguration$MicrometerConfiguration`
带着 `@ConditionalOnClass(feign.micrometer.MicrometerObservationCapability)`，
而 `MicrometerObservationCapability` 在 **`io.github.openfeign:feign-micrometer`** 里，
starter **不会**传递它。

修复：在 order-service 和 payment-service 加

```xml
<dependency>
  <groupId>io.github.openfeign</groupId>
  <artifactId>feign-micrometer</artifactId>
</dependency>
```

版本由 Spring Cloud BOM 管理 = 13.6.1。

修复后一次下单的 trace 覆盖全部 6 个服务（11 个 span）：

```
ticket-gateway          http post (SERVER/CLIENT)
ticket-order-service    http post /api/order (SERVER)
ticket-order-service    http get (CLIENT -> movie)
ticket-order-service    http post (CLIENT -> seat)
ticket-order-service    http post (CLIENT -> user)
ticket-movie-service    http get /api/schedule/{id}
ticket-seat-service     http post /api/seat/lock
ticket-user-service     http post /api/account/freeze
ticket-order-service    ticket.order.created send (PRODUCER)
ticket-notification-service  ticket.order.created receive (CONSUMER)
```

**2. `RReliableQueue` 是 Redisson PRO 功能，社区版不可用**

计划里的任务 3 假设 `RReliableQueue` 可用。实测 Redisson 3.52.0 社区版：

```
java.lang.UnsupportedOperationException: This feature is implemented in the Redisson PRO version.
    at org.redisson.Redisson.getReliableQueue(Redisson.java:959)
```

order-service 直接启动失败（Bean 构造异常）。

**替代方案**：`RDelayedQueue` + `RBlockingQueue`（社区版可用）

```java
RBlockingQueue<String> queue = redisson.getBlockingQueue("order:timeout");
RDelayedQueue<String> delayed = redisson.getDelayedQueue(queue);
delayed.offer(orderNo, delay.toMillis(), TimeUnit.MILLISECONDS);
```

语义上的损失，以及用什么补：

| PRO 可靠队列 | 本实现 | 补偿手段 |
|---|---|---|
| 手动 ack | 成功才 `poll()` 移除 | `cancel()` 是条件 UPDATE，重复执行幂等 |
| 投递次数上限 | 无 | 失败留在队头，下个周期重试；毒消息风险由扫表兜底 |
| 自动 DLQ | 无 | 本项目 DLQ 的演示放在 Kafka 侧（`<topic>.DLT`） |

`RDelayedQueue` 的 Redis key 带 hash tag：`redisson_delay_queue_timeout:{order:timeout}`。

### 实测数据

| 验证项 | 结果 |
|---|---|
| Zipkin 跨服务链路 | 一次下单 11 个 span，覆盖 6 个服务 |
| 日志 traceId | 同一请求在 order 与 notification 中为同一个 32 位值（Kafka 消费端一致） |
| Kafka 生产→消费 | PRODUCER span 与 CONSUMER span 父子关系正确 |
| 毒消息 | 重试 2 次（间隔 1s）→ 进入 `ticket.payment.succeeded.DLT` → 后续正常消息继续消费 |
| 幂等消费 | 同一消息发 2 次，`notification:log` 里只有 1 条；去重 key TTL ≈ 24h（86391s） |
| 延迟关单 | `timeout-minutes=1` 下单，3 秒后 `OrderTimeoutConsumer` 关闭订单、座位释放、余额解冻 |

### 其他踩坑

- **`mvn clean` 会失败**：正在运行的 `java -jar` 锁住了 target 下的 jar（Windows）。
  必须先停服务再 `clean install`。
- **`docker exec` 的容器内绝对路径被 Git Bash 改写**：
  `/opt/kafka/bin/...` 变成了 `C:/java/git/Git/opt/kafka/...`。
  命令前加 `MSYS_NO_PATHCONV=1`（只对单条 docker 命令加，不要全局设，
  全局设会让 Maven 的启动脚本挂掉）。
- **中文日志在 Git Bash 里 grep 不到**：日志是 GBK 编码。
  用英文/类名/`orderNo=` 之类的 ASCII 串做 grep。

### 未执行的部分

计划里的 `git commit` 步骤**全部跳过**——按用户要求不自动提交。
改动目前都在工作区，未暂存。

---

## 本计划的完成标志

- [x] `mvn clean install` 全绿
- [x] Zipkin 里能看到一条跨 gateway → order → seat/user/movie 的完整链路
- [x] 控制台日志的 `[traceId]` 非空，且同一请求在多个服务里是同一个值
- [x] Kafka 生产/消费两端的 span 在同一个 trace 里
- [x] 毒消息重试后进入 `ticket.payment.succeeded.DLT`，且分区未被阻塞
- [x] 重复事件只产生一条通知记录
- [x] 延迟队列能在超时后关闭订单（日志里是「延迟关单处理完成」，不是「超时关单」）

## 给计划 6 的输入

本计划结束后，还剩：

1. **ELK**：JSON 日志 → Filebeat → Kafka → Logstash → ES → Kibana
2. **Prometheus + Grafana**：JVM / HTTP / 业务指标
3. **AlertManager**：告警规则 → webhook 到 notification-service
4. **演练手册**：把前面所有计划串成可复现的章节
