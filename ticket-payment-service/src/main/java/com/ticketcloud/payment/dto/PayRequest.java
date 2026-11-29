package com.ticketcloud.payment.dto;

import jakarta.validation.constraints.NotBlank;

public class PayRequest {

    @NotBlank(message = "订单号不能为空")
    private String orderNo;

    /** 当前只支持 WECHAT；保留字段用于后续扩展 */
    private String channel = "WECHAT";

    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public String getChannel() { return channel; }
    public void setChannel(String channel) { this.channel = channel; }
}
