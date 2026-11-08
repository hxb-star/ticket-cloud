package com.ticketcloud.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;

@RefreshScope
@ConfigurationProperties(prefix = "ticket.order")
public class OrderProperties {

    /** 订单多久未支付自动关闭（分钟） */
    private long timeoutMinutes = 15;

    /** 定时扫表的间隔（毫秒） */
    private long scanIntervalMs = 30000;

    /** 单个用户最多同时存在几个未支付订单 */
    private int maxPendingPerUser = 1;

    public long getTimeoutMinutes() { return timeoutMinutes; }
    public void setTimeoutMinutes(long timeoutMinutes) { this.timeoutMinutes = timeoutMinutes; }
    public long getScanIntervalMs() { return scanIntervalMs; }
    public void setScanIntervalMs(long scanIntervalMs) { this.scanIntervalMs = scanIntervalMs; }
    public int getMaxPendingPerUser() { return maxPendingPerUser; }
    public void setMaxPendingPerUser(int maxPendingPerUser) { this.maxPendingPerUser = maxPendingPerUser; }
}
