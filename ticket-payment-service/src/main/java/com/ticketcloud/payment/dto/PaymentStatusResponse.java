package com.ticketcloud.payment.dto;

import java.time.LocalDateTime;

public class PaymentStatusResponse {

    private String paymentNo;
    private String orderNo;
    private String status;
    private String tradeState;
    private LocalDateTime paidAt;

    public PaymentStatusResponse() {}

    public PaymentStatusResponse(String paymentNo, String orderNo, String status,
                                 String tradeState, LocalDateTime paidAt) {
        this.paymentNo = paymentNo;
        this.orderNo = orderNo;
        this.status = status;
        this.tradeState = tradeState;
        this.paidAt = paidAt;
    }

    public String getPaymentNo() { return paymentNo; }
    public void setPaymentNo(String paymentNo) { this.paymentNo = paymentNo; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getTradeState() { return tradeState; }
    public void setTradeState(String tradeState) { this.tradeState = tradeState; }
    public LocalDateTime getPaidAt() { return paidAt; }
    public void setPaidAt(LocalDateTime paidAt) { this.paidAt = paidAt; }
}
