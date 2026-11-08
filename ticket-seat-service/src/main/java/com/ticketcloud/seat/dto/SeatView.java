package com.ticketcloud.seat.dto;

public class SeatView {

    private Long seatId;
    private Integer rowNo;
    private Integer colNo;
    /** 0 可售 / 1 已锁 / 2 已售 */
    private Integer status;

    public SeatView() {}

    public SeatView(Long seatId, Integer rowNo, Integer colNo, Integer status) {
        this.seatId = seatId;
        this.rowNo = rowNo;
        this.colNo = colNo;
        this.status = status;
    }

    public Long getSeatId() { return seatId; }
    public void setSeatId(Long seatId) { this.seatId = seatId; }
    public Integer getRowNo() { return rowNo; }
    public void setRowNo(Integer rowNo) { this.rowNo = rowNo; }
    public Integer getColNo() { return colNo; }
    public void setColNo(Integer colNo) { this.colNo = colNo; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
}
