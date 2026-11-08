package com.ticketcloud.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;

/**
 * 取消订单补偿任务的扫描与退避参数。
 *
 * 单独一个前缀而不是塞进 OrderProperties：这些值只属于 outbox 扫描器，
 * 和超时关单的 timeout/scan 参数不是同一组关注点。
 */
@RefreshScope
@ConfigurationProperties(prefix = "ticket.order.compensation")
public class OrderCompensationProperties {

    /** 扫描间隔（毫秒） */
    private long scanIntervalMs = 10000;

    /** 单轮最多处理多少条任务 */
    private int batchSize = 100;

    /** 首次重试等待（秒） */
    private long initialBackoffSeconds = 10;

    /** 退避上限（秒） */
    private long maxBackoffSeconds = 600;

    /** 重试次数达到该值后输出 ERROR 日志，配合告警规则 */
    private int alertAfterAttempts = 8;

    public long getScanIntervalMs() { return scanIntervalMs; }
    public void setScanIntervalMs(long scanIntervalMs) { this.scanIntervalMs = scanIntervalMs; }
    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
    public long getInitialBackoffSeconds() { return initialBackoffSeconds; }
    public void setInitialBackoffSeconds(long initialBackoffSeconds) { this.initialBackoffSeconds = initialBackoffSeconds; }
    public long getMaxBackoffSeconds() { return maxBackoffSeconds; }
    public void setMaxBackoffSeconds(long maxBackoffSeconds) { this.maxBackoffSeconds = maxBackoffSeconds; }
    public int getAlertAfterAttempts() { return alertAfterAttempts; }
    public void setAlertAfterAttempts(int alertAfterAttempts) { this.alertAfterAttempts = alertAfterAttempts; }
}
