package com.ticketcloud.order.dto;

import java.math.BigDecimal;

/** 与 payment-service 发的事件字段一致（结构相同，不是同一个类） */
public class PaymentSucceededEvent {

    private String paymentNo;
    private String orderNo;
    private Long userId;
    private BigDecimal amount;

    public String getPaymentNo() { return paymentNo; }
    public void setPaymentNo(String paymentNo) { this.paymentNo = paymentNo; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
}
