package com.ticketcloud.seat.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.seat.dto.SeatInitRequest;
import com.ticketcloud.seat.entity.Seat;
import com.ticketcloud.seat.mapper.SeatMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SeatInitService {

    private static final int DEFAULT_ROWS = 6;
    private static final int DEFAULT_COLS = 8;
    private static final int MAX_SEATS = 1000;

    private final SeatMapper seatMapper;

    public SeatInitService(SeatMapper seatMapper) {
        this.seatMapper = seatMapper;
    }

    @Transactional
    public int init(SeatInitRequest req) {
        if (req == null || req.getScheduleId() == null || req.getScheduleId() <= 0) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "scheduleId 不合法");
        }

        int rows = req.getRows() == null ? DEFAULT_ROWS : req.getRows();
        int cols = req.getCols() == null ? DEFAULT_COLS : req.getCols();
        if (rows <= 0 || cols <= 0 || (long) rows * cols > MAX_SEATS) {
            throw new BusinessException(ResultCode.BAD_REQUEST,
                    "座位网格不合法，单场最多 " + MAX_SEATS + " 个座位");
        }

        Long existing = seatMapper.selectCount(
                Wrappers.<Seat>lambdaQuery().eq(Seat::getScheduleId, req.getScheduleId()));
        if (existing != null && existing > 0) {
            return existing.intValue();
        }

        int count = 0;
        for (int rowNo = 1; rowNo <= rows; rowNo++) {
            for (int colNo = 1; colNo <= cols; colNo++) {
                Seat seat = new Seat();
                seat.setScheduleId(req.getScheduleId());
                seat.setRowNo(rowNo);
                seat.setColNo(colNo);
                seat.setSeatType(0);
                seat.setStatus(0);
                seat.setVersion(0);
                seatMapper.insert(seat);
                count++;
            }
        }
        return count;
    }
}
