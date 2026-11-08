package com.ticketcloud.seat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public class LockSeatRequest {

    @NotNull(message = "场次不能为空")
    private Long scheduleId;

    @NotEmpty(message = "至少选择一个座位")
    private List<Long> seatIds;

    @NotBlank(message = "订单号不能为空")
    private String orderNo;

    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public List<Long> getSeatIds() { return seatIds; }
    public void setSeatIds(List<Long> seatIds) { this.seatIds = seatIds; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
}
