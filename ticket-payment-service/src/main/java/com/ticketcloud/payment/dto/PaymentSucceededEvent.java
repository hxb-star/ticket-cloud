package com.ticketcloud.payment.dto;

import java.math.BigDecimal;

/**
 * 发到 Kafka 的事件体。
 *
 * 【只放接收方真正需要的字段】，不要直接发数据库实体 ——
 * 实体加一个内部字段（比如 version）就会莫名其妙流到别的服务。
 */
public class PaymentSucceededEvent {

    private String paymentNo;
    private String orderNo;
    private Long userId;
    private BigDecimal amount;

    public PaymentSucceededEvent() {}

    public PaymentSucceededEvent(String paymentNo, String orderNo, Long userId, BigDecimal amount) {
        this.paymentNo = paymentNo;
        this.orderNo = orderNo;
        this.userId = userId;
        this.amount = amount;
    }

    public String getPaymentNo() { return paymentNo; }
    public void setPaymentNo(String paymentNo) { this.paymentNo = paymentNo; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
}
