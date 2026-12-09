package com.ticketcloud.order.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.order.config.RocketMQProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.message.MessageBuilder;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 投递超时关单的 RocketMQ 定时消息。
 *
 * 【失败不抛异常】—— 下单是主链路，定时消息只是「精确触发」。
 * 发送失败最多让关单从分钟级退化到扫表周期（默认 30 秒），
 * 不应该让用户下不了单。失败会打 error 日志 + Micrometer 计数。
 */
@Component
public class OrderTimeoutPublisher {

    private static final Logger log = LoggerFactory.getLogger(OrderTimeoutPublisher.class);

    /**
     * 消息用户属性名。RocketMQ 客户端不在 Micrometer 的自动传播范围内，
     * 这里手工把 traceId 放进消息属性，消费端取出后写回 MDC，保证日志可关联。
     * 与 HTTP 的 X-Trace-Id 保持同名，排查时不用记两套 key。
     */
    public static final String TRACE_ID_PROPERTY = "X-Trace-Id";

    private static final String MDC_TRACE_ID = "traceId";

    private final Producer producer;
    private final ObjectMapper objectMapper;
    private final RocketMQProperties props;
    private final MeterRegistry meterRegistry;

    public OrderTimeoutPublisher(Producer producer,
                                 ObjectMapper objectMapper,
                                 RocketMQProperties props,
                                 MeterRegistry meterRegistry) {
        this.producer = producer;
        this.objectMapper = objectMapper;
        this.props = props;
        this.meterRegistry = meterRegistry;
    }

    /**
     * @param orderNo  订单号，同时作为消息 key，便于按订单检索
     * @param expireAt 订单的过期时间（与扫表条件同一个时间基准）
     */
    public void schedule(String orderNo, LocalDateTime expireAt) {
        long expireAtMs = expireAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        long now = System.currentTimeMillis();

        // RocketMQ 要求未来时间；过去的时间会被立即投递
        long deliverAt = Math.max(expireAtMs, now + 1000L);

        long maxDelayMs = Duration.ofMinutes(props.getMaxDelayMinutes()).toMillis();
        if (deliverAt - now > maxDelayMs) {
            // 不能截断后发送：截断会把订单提前关掉
            meter("skipped");
            log.warn("超时时长超过 RocketMQ 上限，交给扫表兜底 orderNo={} deliverAt={}",
                    orderNo, Instant.ofEpochMilli(deliverAt));
            return;
        }

        try {
            byte[] body = objectMapper.writeValueAsBytes(
                    new OrderTimeoutPayload(orderNo, expireAtMs));

            MessageBuilder builder = ClientServiceProvider.loadService()
                    .newMessageBuilder()
                    .setTopic(props.getTopic())
                    .setTag(props.getTag())
                    .setKeys(orderNo)
                    .setBody(body)
                    .setDeliveryTimestamp(deliverAt);

            // 下单请求线程里由 Micrometer Tracing 写入 MDC；定时任务等无上下文场景为 null，跳过。
            String traceId = MDC.get(MDC_TRACE_ID);
            if (traceId != null && !traceId.isBlank()) {
                builder.addProperty(TRACE_ID_PROPERTY, traceId);
            }

            Message message = builder.build();

            producer.sendAsync(message).whenComplete((receipt, ex) -> {
                if (ex != null) {
                    meter("failure");
                    log.error("RocketMQ 延迟关单投递失败，等待扫表兜底 orderNo={}", orderNo, ex);
                    return;
                }
                meter("success");
                log.info("RocketMQ 延迟关单已投递 orderNo={} deliverAt={} messageId={}",
                        orderNo, Instant.ofEpochMilli(deliverAt), receipt.getMessageId());
            });
        } catch (Exception e) {
            // 序列化失败、Producer 已关闭等同步异常
            meter("failure");
            log.error("RocketMQ 延迟关单投递失败，等待扫表兜底 orderNo={}", orderNo, e);
        }
    }

    private void meter(String result) {
        meterRegistry.counter("ticket.rocketmq.timeout.schedule", "result", result).increment();
    }
}
