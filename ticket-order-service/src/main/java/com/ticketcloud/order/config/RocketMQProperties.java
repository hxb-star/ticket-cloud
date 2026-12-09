package com.ticketcloud.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * RocketMQ 只承担一件事：订单超时关单的定时消息。
 *
 * 【不要加 @RefreshScope】—— ClientConfiguration / Producer / PushConsumer
 * 都是长连接客户端，无法随配置推送热重建。改这里必须重启 order-service。
 * 订单超时时长本身仍然走 {@link OrderProperties}，可以在 Nacos 热更新。
 *
 * 跟@ConfigurationPropertiesScan配合使用,会自动注册成bean
 */
@ConfigurationProperties(prefix = "ticket.rocketmq")
public class RocketMQProperties {

    /** Proxy gRPC 地址。必须 IP 直连，不要写 localhost/主机名。 */
    private String endpoints = "127.0.0.1:18081";

    /** gRPC 请求超时 */
    private Duration requestTimeout = Duration.ofSeconds(3);

    /** 客户端启动时连接 Proxy 的重试次数 */
    private int maxStartupAttempts = 5;

    /** 定时消息 topic，必须是 DELAY 类型 */
    private String topic = "ticket-order-timeout";

    private String tag = "ORDER_TIMEOUT";

    private String consumerGroup = "ticket-order-timeout-consumer";

    /** Producer 发送失败时的 SDK 内部重试次数 */
    private int producerMaxAttempts = 3;

    /** 消费线程数。默认 20 对本项目太大。 */
    private int consumptionThreadCount = 4;

    private int maxCacheMessageCount = 64;

    /**
     * 超过这个时长就不投递定时消息，交给扫表兜底。
     * RocketMQ 默认最大 24 小时；这里提前一层，避免业务配置误设成几天。
     * 注意是「不发送」而不是「截断后发送」——截断会把订单提前关掉。
     */
    private long maxDelayMinutes = 1440;

    public String getEndpoints() { return endpoints; }
    public void setEndpoints(String endpoints) { this.endpoints = endpoints; }
    public Duration getRequestTimeout() { return requestTimeout; }
    public void setRequestTimeout(Duration requestTimeout) { this.requestTimeout = requestTimeout; }
    public int getMaxStartupAttempts() { return maxStartupAttempts; }
    public void setMaxStartupAttempts(int maxStartupAttempts) { this.maxStartupAttempts = maxStartupAttempts; }
    public String getTopic() { return topic; }
    public void setTopic(String topic) { this.topic = topic; }
    public String getTag() { return tag; }
    public void setTag(String tag) { this.tag = tag; }
    public String getConsumerGroup() { return consumerGroup; }
    public void setConsumerGroup(String consumerGroup) { this.consumerGroup = consumerGroup; }
    public int getProducerMaxAttempts() { return producerMaxAttempts; }
    public void setProducerMaxAttempts(int producerMaxAttempts) { this.producerMaxAttempts = producerMaxAttempts; }
    public int getConsumptionThreadCount() { return consumptionThreadCount; }
    public void setConsumptionThreadCount(int consumptionThreadCount) { this.consumptionThreadCount = consumptionThreadCount; }
    public int getMaxCacheMessageCount() { return maxCacheMessageCount; }
    public void setMaxCacheMessageCount(int maxCacheMessageCount) { this.maxCacheMessageCount = maxCacheMessageCount; }
    public long getMaxDelayMinutes() { return maxDelayMinutes; }
    public void setMaxDelayMinutes(long maxDelayMinutes) { this.maxDelayMinutes = maxDelayMinutes; }
}
