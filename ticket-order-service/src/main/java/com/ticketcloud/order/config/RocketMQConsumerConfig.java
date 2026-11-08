package com.ticketcloud.order.config;

import com.ticketcloud.order.consumer.OrderTimeoutMessageListener;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.consumer.FilterExpression;
import org.apache.rocketmq.client.apis.consumer.PushConsumer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

/**
 * 超时关单的 PushConsumer。
 *
 * build() 内部已经启动消费；Proxy 不可用时 build() 抛 ClientException，
 * order-service 会启动失败。这是刻意的 fail-fast：精确关单不可用时
 * 不要让服务「看起来正常」。扫表兜底仍然能关单，但那是降级，不是默认状态。
 */
@Configuration
public class RocketMQConsumerConfig {

    @Bean(destroyMethod = "close")
    public PushConsumer orderTimeoutPushConsumer(ClientConfiguration configuration,
                                                 RocketMQProperties props,
                                                 OrderTimeoutMessageListener listener)
            throws ClientException {
        return ClientServiceProvider.loadService()
                .newPushConsumerBuilder()
                .setClientConfiguration(configuration)
                .setConsumerGroup(props.getConsumerGroup())
                .setSubscriptionExpressions(Map.of(props.getTopic(), FilterExpression.SUB_ALL))
                .setMessageListener(listener)
                .setConsumptionThreadCount(props.getConsumptionThreadCount())
                .setMaxCacheMessageCount(props.getMaxCacheMessageCount())
                .build();
    }
}
