package com.ticketcloud.payment.dto;

import java.math.BigDecimal;

/** 与 order-service 的 OrderResponse 字段一致的本地副本（结构相同，不是同一个类） */
public class OrderView {

    private String orderNo;
    private Long userId;
    private BigDecimal totalAmount;
    private String status;

    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public void setTotalAmount(BigDecimal totalAmount) { this.totalAmount = totalAmount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
}
