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
 * 行为：监听器抛异常 → 重试 2 次（间隔 1 秒）→ 仍失败则把原始消息投递到
 * {@code <原topic>.DLT}，然后跳过这条记录，分区继续消费。
 *
 * 不配这个的话，Spring Kafka 的默认行为是【无限重试】—— 一条毒消息会让整个
 * 分区卡死，后面的正常消息永远消费不到。
 *
 * 和 manual_immediate 的关系：手动 ack 决定「什么时候算处理完」，
 * 这个错误处理器决定「处理失败之后怎么办」。两者缺一不可 ——
 * 只开手动 ack 而没有错误处理器，失败消息的 offset 不会提交，
 * 重启后会反复重投（at-least-once 的典型表现）。
 */
@Configuration
public class KafkaErrorHandlingConfig {

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        // 第二个参数决定 DLT 的落点：<原topic>.DLT，分区号沿用原消息。
        // 用同名分区可以让 DLT 里保持与原主题一致的消息顺序。
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                template,
                (record, ex) -> new TopicPartition(record.topic() + ".DLT", record.partition()));

        // FixedBackOff(间隔毫秒, 重试次数)：2 次重试 + 首次处理 = 一共尝试 3 次。
        return new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 2L));
    }
}
