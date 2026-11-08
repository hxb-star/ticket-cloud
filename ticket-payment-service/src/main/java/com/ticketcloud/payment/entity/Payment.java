package com.ticketcloud.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("payment")
public class Payment {

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 支付流水号，全局唯一 */
    private String paymentNo;
    /** 关联订单号，关联 order.order_no */
    private String orderNo;
    /** 支付用户 ID，关联 user.id */
    private Long userId;
    /** 支付金额（元） */
    private BigDecimal amount;
    /** 支付渠道：ALIPAY / WECHAT / MOCK */
    private String channel;
    /** 支付状态：INIT 已创建 / SUCCESS 成功 / FAILED 失败 */
    private String status;
    /** 支付完成时间，未成功为 null */
    private LocalDateTime paidAt;
    /** 创建时间 */
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getPaymentNo() { return paymentNo; }
    public void setPaymentNo(String paymentNo) { this.paymentNo = paymentNo; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getChannel() { return channel; }
    public void setChannel(String channel) { this.channel = channel; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getPaidAt() { return paidAt; }
    public void setPaidAt(LocalDateTime paidAt) { this.paidAt = paidAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
