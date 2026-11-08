package com.ticketcloud.user.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 扣款请求。
 *
 * freeze / unfreeze / deduct 三个资金操作都以 orderNo 为幂等键，
 * 所以 orderNo 必须是必填项，不能做成可选参数让调用方漏传。
 */
public class DeductRequest {

    @NotNull(message = "userId 不能为空")
    private Long userId;

    @NotNull(message = "金额不能为空")
    @DecimalMin(value = "0.01", message = "金额必须大于 0")
    private BigDecimal amount;

    @NotBlank(message = "orderNo 不能为空")
    @Size(max = 32, message = "orderNo 过长")
    private String orderNo;

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
}
