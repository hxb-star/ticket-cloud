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
                .config(TopicConfig.RETENTION_MS_CONFIG, Long.toString(retentionMs))
                .build();
    }
}
