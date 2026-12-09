package com.ticketcloud.order.config;

import com.ticketcloud.order.service.OrderService;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * 显式声明出票事件 topic，不依赖 broker 的 auto-create。
 *
 * DLT 必须显式建：DeadLetterPublishingRecoverer 找不到 topic 时死信投递失败，
 * 消息就真丢了。分区/副本默认值与 payment-service 保持一致。
 *
 * 一条消息只会发到该 Topic 的**某一个分区**，不会复制到多个分区
 * 消息带 `key`，Kafka 对 key 做 hash，然后 `hash(key) % 分区总数`，固定落到同一个分区。
 * 👉 同一个 key 的消息，永远在同一个分区，保证这个 key 的消息顺序
 * key = null（没指定 key）
 * 使用轮询策略：依次往各个分区发，尽量均匀分散消息
 * 也可以手动指定 partition
 *
 * > **同一个消费组，最多只有一个消费者消费这个分区**
 * > 所以：
 *
 * - 分区数 = 这个消费组内可以并发消费的最大消费者数量
 * - 消费者数量 > 分区数：多余消费者空闲，拿不到消息
 */
@Configuration
public class KafkaTopicConfig {

    private static final String DLT_SUFFIX = ".DLT";

    @Bean
    public NewTopic ticketsIssuedTopic(
            @Value("${ticket.kafka.topic.partitions:3}") int partitions,
            @Value("${ticket.kafka.topic.replicas:1}") int replicas,
            @Value("${ticket.kafka.topic.retention-ms:604800000}") long retentionMs) {
        return build(OrderService.TOPIC_TICKETS_ISSUED, partitions, replicas, retentionMs);
    }

    @Bean
    public NewTopic ticketsIssuedDltTopic(
            @Value("${ticket.kafka.topic.partitions:3}") int partitions,
            @Value("${ticket.kafka.topic.replicas:1}") int replicas,
            @Value("${ticket.kafka.topic.dlt-retention-ms:2592000000}") long retentionMs) {
        return build(OrderService.TOPIC_TICKETS_ISSUED + DLT_SUFFIX,
                partitions, replicas, retentionMs);
    }

    private NewTopic build(String name, int partitions, int replicas, long retentionMs) {
        return TopicBuilder.name(name)
                .partitions(partitions)
                .replicas(replicas)
                /**
                 * 设 置消息保留时长
                 * 主 topic tickets-issued：默认 604800000 ms = 7 天
                 * DLT tickets-issued.DLT：默认 2592000000 ms = 30 天（死信留更久，便于排查）
                 */
                .config(TopicConfig.RETENTION_MS_CONFIG, Long.toString(retentionMs))
                .build();
    }
}
