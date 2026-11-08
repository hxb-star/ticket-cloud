package com.ticketcloud.order.config;

import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RocketMQ Producer。只有超时关单一个使用方。
 *
 * 5.x gRPC 客户端连的是 Proxy（18081），不是 broker 的 10911。
 * 这里不做「Proxy 不可用时降级为不下发」：发送失败由
 * OrderTimeoutPublisher 记录指标并交给扫表兜底。
 */
@Configuration
public class RocketMQProducerConfig {

    @Bean
    public ClientConfiguration rocketmqClientConfiguration(RocketMQProperties props) {
        return ClientConfiguration.newBuilder()
                .setEndpoints(props.getEndpoints())
                .setRequestTimeout(props.getRequestTimeout())
                .setMaxStartupAttempts(props.getMaxStartupAttempts())
                .build();
    }

    /**
     * ProducerBuilder.build() 内部已经完成启动，没有单独的 start()。
     * 关闭由 Spring 调用 close()。
     */
    @Bean(destroyMethod = "close")
    public Producer rocketmqProducer(ClientConfiguration configuration,
                                     RocketMQProperties props) throws ClientException {
        return ClientServiceProvider.loadService()
                .newProducerBuilder()
                .setClientConfiguration(configuration)
                .setTopics(props.getTopic())
                .setMaxAttempts(props.getProducerMaxAttempts())
                .build();
    }
}
