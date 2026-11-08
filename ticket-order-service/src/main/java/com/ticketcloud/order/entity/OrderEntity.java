package com.ticketcloud.order.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 类名不叫 Order —— order 是 SQL 保留字，表名照样要反引号。 */
@TableName("`order`")
public class OrderEntity {

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 订单号，业务主键，全局唯一 */
    private String orderNo;
    /** 下单用户 ID，关联 user.id */
    private Long userId;
    /** 场次 ID，关联 schedule.id */
    private Long scheduleId;
    /** 座位 ID 列表，JSON 数组字符串，例如 [1,2,3] */
    private String seatIds;
    /** 订单总金额（元） */
    private BigDecimal totalAmount;
    /**
     * 订单状态：PENDING_PAYMENT / PAID_UNSETTLED / PAID / COMPLETED / CANCELLED / REFUNDED。
     * PAID_UNSETTLED 是支付成功但扣款未完成的中间态，仅用于消息重投时继续扣款。
     */
    private String status;
    /** 待支付超时时间，超时未支付由定时任务取消 */
    private LocalDateTime expireAt;
    /** 下单时间 */
    private LocalDateTime createdAt;
    /** 支付成功时间，未支付为 null */
    private LocalDateTime paidAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public String getSeatIds() { return seatIds; }
    public void setSeatIds(String seatIds) { this.seatIds = seatIds; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public void setTotalAmount(BigDecimal totalAmount) { this.totalAmount = totalAmount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getExpireAt() { return expireAt; }
    public void setExpireAt(LocalDateTime expireAt) { this.expireAt = expireAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getPaidAt() { return paidAt; }
    public void setPaidAt(LocalDateTime paidAt) { this.paidAt = paidAt; }
}
