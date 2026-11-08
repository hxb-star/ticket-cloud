package com.ticketcloud.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;

/**
 * 故障注入开关。只用于演练，生产环境绝不该出现这个类 ——
 * 它能让人为地把一笔下单打成失败，用来观察 Seata 的回滚。
 */
@RefreshScope
@ConfigurationProperties(prefix = "ticket.chaos")
public class ChaosProperties {

    /** true = 锁座成功后、冻结余额前人为抛异常，用来演示全局回滚 */
    private boolean failAfterSeatLock = false;

    public boolean isFailAfterSeatLock() { return failAfterSeatLock; }
    public void setFailAfterSeatLock(boolean failAfterSeatLock) { this.failAfterSeatLock = failAfterSeatLock; }
}
