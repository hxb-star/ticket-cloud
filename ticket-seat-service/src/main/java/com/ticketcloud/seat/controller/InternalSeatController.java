package com.ticketcloud.seat.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.seat.dto.SeatInitRequest;
import com.ticketcloud.seat.service.SeatInitService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 服务间内部接口。路径不在 /api/** 下，网关不转发，外网不可达。
 */
@RestController
@RequestMapping("/internal/seat")
public class InternalSeatController {

    private final SeatInitService seatInitService;

    public InternalSeatController(SeatInitService seatInitService) {
        this.seatInitService = seatInitService;
    }

    @PostMapping("/init")
    public Result<Integer> init(@RequestBody SeatInitRequest req) {
        return Result.success(seatInitService.init(req));
    }
}
