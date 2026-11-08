package com.ticketcloud.seat.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;

@RefreshScope
@ConfigurationProperties(prefix = "ticket.seat")
public class SeatLockProperties {

    /**
     * 座位占位存活时长（分钟）。
     *
     * Redis key 到期会自动删除，但数据库的 seat.status 不会因此恢复；
     * DB 侧的最终一致由 SeatReclaimService 的定时回收任务负责。
     */
    private long lockTtlMinutes = 15;

    private Reclaim reclaim = new Reclaim();

    public long getLockTtlMinutes() { return lockTtlMinutes; }
    public void setLockTtlMinutes(long lockTtlMinutes) { this.lockTtlMinutes = lockTtlMinutes; }

    public Reclaim getReclaim() { return reclaim; }
    public void setReclaim(Reclaim reclaim) { this.reclaim = reclaim; }

    /** 过期占位回收任务的配置。 */
    public static class Reclaim {

        private boolean enabled = true;

        /**
         * 扫描间隔。@Scheduled 的 fixedDelayString 在启动时解析占位符，
         * 所以 Nacos 热更新只对 enabled / graceMinutes / batchSize 生效，
         * 改这个值需要重启。
         */
        private long intervalMs = 30000;

        /**
         * 宽限期：只回收 lock_expire_at 早于 now - graceMinutes 的占位。
         * 给订单取消/释放的实时链路留一点余量，减少无意义的订单状态查询。
         */
        private long graceMinutes = 1;

        /** 每轮最多扫描的座位数，避免一次拉全表。 */
        private int batchSize = 100;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public long getIntervalMs() { return intervalMs; }
        public void setIntervalMs(long intervalMs) { this.intervalMs = intervalMs; }

        public long getGraceMinutes() { return graceMinutes; }
        public void setGraceMinutes(long graceMinutes) { this.graceMinutes = graceMinutes; }

        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
    }
}
