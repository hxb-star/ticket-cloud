package com.ticketcloud.seat.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.seat.dto.SeatMapResponse;
import com.ticketcloud.seat.dto.SeatView;
import com.ticketcloud.seat.entity.Seat;
import com.ticketcloud.seat.mapper.SeatMapper;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class SeatMapService {

    private final SeatMapper seatMapper;

    public SeatMapService(SeatMapper seatMapper) {
        this.seatMapper = seatMapper;
    }

    /**
     * 座位图。纯读，直接查库 —— 48 行数据不值得为它加一层缓存，
     * 而缓存会引入「缓存与库不一致」这个新的故障模式。
     * 热点问题由计划 4 的 Sentinel 限流解决，不是靠缓存。
     */
    public SeatMapResponse getMap(Long scheduleId) {
        List<Seat> seats = seatMapper.selectList(
                Wrappers.<Seat>lambdaQuery()
                        .eq(Seat::getScheduleId, scheduleId)
                        .orderByAsc(Seat::getRowNo)
                        .orderByAsc(Seat::getColNo));

        if (seats.isEmpty()) {
            throw new BusinessException(ResultCode.NOT_FOUND, "场次不存在或未开放选座");
        }

        int rows = seats.stream().mapToInt(Seat::getRowNo).max().orElse(0);
        int cols = seats.stream().mapToInt(Seat::getColNo).max().orElse(0);

        SeatMapResponse resp = new SeatMapResponse();
        resp.setScheduleId(scheduleId);
        resp.setRows(rows);
        resp.setCols(cols);
        resp.setSeats(seats.stream()
                .map(s -> new SeatView(s.getId(), s.getRowNo(), s.getColNo(), s.getStatus()))
                .toList());
        return resp;
    }
}
