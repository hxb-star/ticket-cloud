package com.ticketcloud.payment.dto;

import jakarta.validation.constraints.NotBlank;

public class PayRequest {

    @NotBlank(message = "订单号不能为空")
    private String orderNo;

    /** 模拟渠道，默认 MOCK */
    private String channel = "MOCK";

    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public String getChannel() { return channel; }
    public void setChannel(String channel) { this.channel = channel; }
}
