package com.ticketcloud.order.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 取消订单的补偿任务（事务性 outbox）。
 *
 * 与订单状态更新在同一个本地事务里写入：订单变成 CANCELLED 就一定有任务，
 * 进程在提交后崩溃也不会丢失补偿。user_id / amount 是取消时的快照，
 * 扫描器不依赖订单表。
 */
@TableName("order_compensation")
public class OrderCompensation {

    public static final String TYPE_UNFREEZE = "UNFREEZE";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_DONE = "DONE";

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 关联订单号，与 type 组成唯一键，保证同一补偿只入队一次 */
    private String orderNo;
    /** 补偿类型：UNFREEZE 解冻用户资金 */
    private String type;
    /** 取消时刻的用户 ID 快照，扫描补偿任务时不回查订单表 */
    private Long userId;
    /** 取消时刻的金额快照（元） */
    private BigDecimal amount;
    /** 任务状态：PENDING 待执行 / DONE 已完成 */
    private String status;
    /** 已重试次数 */
    private Integer attempts;
    /** 下次重试时间，扫描器按 status + nextRetryAt 取到期任务 */
    private LocalDateTime nextRetryAt;
    /** 最近一次失败原因，成功后可为 null */
    private String lastError;
    /** 创建时间 */
    private LocalDateTime createdAt;
    /** 最后更新时间 */
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getAttempts() { return attempts; }
    public void setAttempts(Integer attempts) { this.attempts = attempts; }
    public LocalDateTime getNextRetryAt() { return nextRetryAt; }
    public void setNextRetryAt(LocalDateTime nextRetryAt) { this.nextRetryAt = nextRetryAt; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
