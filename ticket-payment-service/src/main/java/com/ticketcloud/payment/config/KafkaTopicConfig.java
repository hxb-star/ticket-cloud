package com.ticketcloud.payment.config;

import com.ticketcloud.payment.service.PaymentService;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * 显式声明 payment 事件相关的 topic，不依赖 broker 的 auto-create。
 *
 * KafkaAdmin（Spring Boot 自动配置）启动时扫描所有 NewTopic bean：
 * - topic 不存在 → 按这里的分区数和副本数创建
 * - topic 已存在但分区数更少 → 尝试增加分区（只能增不能减）
 * - topic 已存在且分区数一致 → 不动
 *
 * DLT 必须显式建：生产关闭 auto-create 后，DeadLetterPublishingRecoverer
 * 找不到 topic 会导致死信投递失败，消息就真丢了。
 *
 * 注意：增加分区会改变 key → partition 的映射，对 orderNo 这种业务 key，
 * 扩容窗口期要留意同一订单的消息落点变化。
 */
@Configuration
public class KafkaTopicConfig {

    private static final String DLT_SUFFIX = ".DLT";

    @Bean
    public NewTopic paymentSucceededTopic(
            @Value("${ticket.kafka.topic.partitions:3}") int partitions,
            @Value("${ticket.kafka.topic.replicas:1}") int replicas,
            @Value("${ticket.kafka.topic.retention-ms:604800000}") long retentionMs) {
        return build(PaymentService.TOPIC_PAYMENT_SUCCEEDED, partitions, replicas, retentionMs);
    }

    @Bean
    public NewTopic paymentSucceededDltTopic(
            @Value("${ticket.kafka.topic.partitions:3}") int partitions,
            @Value("${ticket.kafka.topic.replicas:1}") int replicas,
            @Value("${ticket.kafka.topic.dlt-retention-ms:2592000000}") long retentionMs) {
        return build(PaymentService.TOPIC_PAYMENT_SUCCEEDED + DLT_SUFFIX,
                partitions, replicas, retentionMs);
    }

    @Bean
    public NewTopic orderCancelledTopic(
            @Value("${ticket.kafka.topic.partitions:3}") int partitions,
            @Value("${ticket.kafka.topic.replicas:1}") int replicas,
            @Value("${ticket.kafka.topic.retention-ms:604800000}") long retentionMs) {
        return build("ticket.order.cancelled", partitions, replicas, retentionMs);
    }

    @Bean
    public NewTopic orderCancelledDltTopic(
            @Value("${ticket.kafka.topic.partitions:3}") int partitions,
            @Value("${ticket.kafka.topic.replicas:1}") int replicas,
            @Value("${ticket.kafka.topic.dlt-retention-ms:2592000000}") long retentionMs) {
        return build("ticket.order.cancelled.DLT", partitions, replicas, retentionMs);
    }

    private NewTopic build(String name, int partitions, int replicas, long retentionMs) {
        return TopicBuilder.name(name)
                .partitions(partitions)
                .replicas(replicas)
                .config(TopicConfig.RETENTION_MS_CONFIG, Long.toString(retentionMs))
                .build();
    }
}
