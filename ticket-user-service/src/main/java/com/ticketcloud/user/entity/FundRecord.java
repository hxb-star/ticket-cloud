package com.ticketcloud.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 资金流水：一笔订单一行，状态 FROZEN → DEDUCTED / RELEASED。
 *
 * order_no 上的唯一索引是 freeze / deduct / unfreeze 三个操作的幂等键。
 * 状态只允许 FROZEN → DEDUCTED / RELEASED 的受控迁移；不删除：它同时承担对账依据。
 */
@TableName("fund_record")
public class FundRecord {

    public static final String STATUS_FROZEN = "FROZEN";
    public static final String STATUS_DEDUCTED = "DEDUCTED";
    public static final String STATUS_RELEASED = "RELEASED";

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 订单号，唯一索引，同时是 freeze / deduct / unfreeze 的幂等键 */
    private String orderNo;
    /** 用户 ID，关联 user.id */
    private Long userId;
    /** 流水金额（元），一笔订单固定金额 */
    private BigDecimal amount;
    /** 流水状态：FROZEN 已冻结 / DEDUCTED 已扣款 / RELEASED 已解冻 */
    private String status;
    /** 创建时间 */
    private LocalDateTime createdAt;
    /** 最后更新时间 */
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
