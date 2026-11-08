package com.ticketcloud.seat.dto;

import java.util.List;

public class SeatMapResponse {

    private Long scheduleId;
    private int rows;
    private int cols;
    private List<SeatView> seats;

    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public int getRows() { return rows; }
    public void setRows(int rows) { this.rows = rows; }
    public int getCols() { return cols; }
    public void setCols(int cols) { this.cols = cols; }
    public List<SeatView> getSeats() { return seats; }
    public void setSeats(List<SeatView> seats) { this.seats = seats; }
}
