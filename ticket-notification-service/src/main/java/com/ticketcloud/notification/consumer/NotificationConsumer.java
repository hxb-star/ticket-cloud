package com.ticketcloud.notification.consumer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.redisson.api.RBucket;
import org.redisson.api.RList;
import org.redisson.api.RedissonClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 出票通知只在订单真正出票后发送：order-service 发布 ticket.tickets.issued，
 * 这里消费并记录。支付成功本身不再触发「已出票」文案。
 */
@Component
public class NotificationConsumer {

    private static final Logger log = LoggerFactory.getLogger(NotificationConsumer.class);
    private static final int KEEP_LAST = 100;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final RedissonClient redisson;
    private final ObjectMapper objectMapper;

    public NotificationConsumer(RedissonClient redisson, ObjectMapper objectMapper) {
        this.redisson = redisson;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = "ticket.order.created")
    public void onOrderCreated(String payload, Acknowledgment ack) throws Exception {
        handle("ORDER_CREATED", payload);
        ack.acknowledge();
    }

    @KafkaListener(topics = "ticket.tickets.issued")
    public void onTicketsIssued(String payload, Acknowledgment ack) throws Exception {
        handle("TICKET_ISSUED", payload);
        ack.acknowledge();
    }

    @KafkaListener(topics = "ticket.order.cancelled")
    public void onOrderCancelled(String payload, Acknowledgment ack) throws Exception {
        handle("ORDER_CANCELLED", payload);
        ack.acknowledge();
    }

    /**
     * 模拟发送通知：打日志 + 写 Redis 列表。本质是站内记录
     *
     * 幂等键 = 事件类型 + orderNo。同一个订单的同一种通知只发一次。
     * 用 RBucket.trySet(value, ttl, unit) —— 对应 Redis 的 SET NX PX，原子操作。
     * TTL 24 小时：足够覆盖 Kafka 的重投窗口，又不会让 key 无限堆积。
     *
     * 注意：幂等命中时【正常返回】，由调用方 ack。重复消息不是失败，
     * 让它进重试/DLT 只会制造无意义的重复投递。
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
        // 控制列表长度，避免无限增长
        while (list.size() > KEEP_LAST) {
            list.remove(0);
        }
    }
}
