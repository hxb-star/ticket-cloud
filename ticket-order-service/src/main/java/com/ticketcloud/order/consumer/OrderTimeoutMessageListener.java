package com.ticketcloud.order.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.order.messaging.OrderTimeoutPayload;
import com.ticketcloud.order.messaging.OrderTimeoutPublisher;
import com.ticketcloud.order.service.OrderService;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.rocketmq.client.apis.consumer.ConsumeResult;
import org.apache.rocketmq.client.apis.consumer.MessageListener;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * 消费超时关单的 RocketMQ 定时消息。
 *
 * 语义与 Kafka 的 PaymentSucceededConsumer 保持一致：
 * - 业务上是终态（已支付/已取消/订单不存在）→ SUCCESS，不重试
 * - 真正的处理异常（DB 不可用、消息解析失败）→ FAILURE，交给 RocketMQ 重试/DLQ
 *
 * cancel() 本身用条件 UPDATE 保证幂等，重复投递不会二次释放座位。
 */
@Component
public class OrderTimeoutMessageListener implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(OrderTimeoutMessageListener.class);

    /**
     * 允许的最大提前量。RocketMQ 定时消息精度约 1 秒，
     * 应用与 broker 的时钟偏差可能让消息略早到达；提前超过这个值就让位给扫表。
     */
    private static final long EARLY_TOLERANCE_MS = 2000L;

    private static final String MDC_TRACE_ID = "traceId";

    private final OrderService orderService;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;

    public OrderTimeoutMessageListener(OrderService orderService,
                                       ObjectMapper objectMapper,
                                       MeterRegistry meterRegistry) {
        this.orderService = orderService;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
    }

    @Override
    public ConsumeResult consume(MessageView messageView) {
        String messageId = messageView.getMessageId().toString();
        String orderNo = null;

        // RocketMQ 不做自动上下文传播，traceId 由生产端放在用户属性里带过来。
        // 消费线程是复用的，finally 必须清理，否则会串到下一次消费。
        String traceId = messageView.getProperties().get(OrderTimeoutPublisher.TRACE_ID_PROPERTY);
        if (traceId != null && !traceId.isBlank()) {
            MDC.put(MDC_TRACE_ID, traceId);
        }

        try {
            String body = StandardCharsets.UTF_8.decode(messageView.getBody()).toString();
            OrderTimeoutPayload payload = objectMapper.readValue(body, OrderTimeoutPayload.class);
            orderNo = payload.orderNo();

            if (orderNo == null || orderNo.isBlank()) {
                throw new IllegalArgumentException("orderNo 为空");
            }

            if (payload.expireAtEpochMilli() - System.currentTimeMillis() > EARLY_TOLERANCE_MS) {
                meter("early");
                log.warn("RocketMQ 定时消息提前到达，交给扫表 orderNo={} messageId={}",
                        orderNo, messageId);
                return ConsumeResult.SUCCESS;
            }

            // true = 本次关闭成功；false = 已支付/已取消/不存在，都是终态
            boolean closed = orderService.cancel(orderNo, "TIMEOUT");
            meter(closed ? "closed" : "skipped");
            log.info("RocketMQ 延迟关单处理完成 orderNo={} closed={} messageId={}",
                    orderNo, closed, messageId);
            return ConsumeResult.SUCCESS;

        } catch (Exception e) {
            meter("failed");
            log.error("RocketMQ 延迟关单失败，将重试或进入 DLQ orderNo={} messageId={}",
                    orderNo, messageId, e);
            return ConsumeResult.FAILURE;
        } finally {
            MDC.remove(MDC_TRACE_ID);
        }
    }

    private void meter(String result) {
        meterRegistry.counter("ticket.rocketmq.timeout.consume", "result", result).increment();
    }
}
