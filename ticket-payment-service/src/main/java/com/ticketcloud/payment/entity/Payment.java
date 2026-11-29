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
    /** 支付状态：INIT 已创建 / SUCCESS 成功 / FAILED 失败 / CLOSED 已关闭 */
    private String status;
    /** 支付完成时间，未成功为 null */
    private LocalDateTime paidAt;
    /** 微信预支付交易会话标识（Native 模式可能为空） */
    private String prepayId;
    /** Native 支付二维码链接 */
    private String codeUrl;
    /** 微信交易状态：NOTPAY/SUCCESS/CLOSED/REVOKED/PAYERROR */
    private String tradeState;
    /** 微信支付交易号 */
    private String transactionId;
    /** 支付成功事件是否已成功发送 */
    private Boolean eventPublished;
    /** 退款状态：NONE / REFUNDING / SUCCESS / FAILED */
    private String refundStatus;
    /** 微信退款单号 */
    private String refundId;
    /** 退款金额（元），全额退款时等于 amount */
    private BigDecimal refundAmount;
    /** 退款成功时间 */
    private LocalDateTime refundedAt;
    /** 退款原因 */
    private String refundReason;
    /** 更新时间 */
    private LocalDateTime updatedAt;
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
    public String getPrepayId() { return prepayId; }
    public void setPrepayId(String prepayId) { this.prepayId = prepayId; }
    public String getCodeUrl() { return codeUrl; }
    public void setCodeUrl(String codeUrl) { this.codeUrl = codeUrl; }
    public String getTradeState() { return tradeState; }
    public void setTradeState(String tradeState) { this.tradeState = tradeState; }
    public String getTransactionId() { return transactionId; }
    public void setTransactionId(String transactionId) { this.transactionId = transactionId; }
    public Boolean getEventPublished() { return eventPublished; }
    public void setEventPublished(Boolean eventPublished) { this.eventPublished = eventPublished; }
    public String getRefundStatus() { return refundStatus; }
    public void setRefundStatus(String refundStatus) { this.refundStatus = refundStatus; }
    public String getRefundId() { return refundId; }
    public void setRefundId(String refundId) { this.refundId = refundId; }
    public BigDecimal getRefundAmount() { return refundAmount; }
    public void setRefundAmount(BigDecimal refundAmount) { this.refundAmount = refundAmount; }
    public LocalDateTime getRefundedAt() { return refundedAt; }
    public void setRefundedAt(LocalDateTime refundedAt) { this.refundedAt = refundedAt; }
    public String getRefundReason() { return refundReason; }
    public void setRefundReason(String refundReason) { this.refundReason = refundReason; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
