package com.ticketcloud.seat.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.seat.dto.LockSeatRequest;
import com.ticketcloud.seat.dto.SeatMapResponse;
import com.ticketcloud.seat.service.SeatLockService;
import com.ticketcloud.seat.service.SeatMapService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * 面向用户的座位图查询 + 面向内部服务的锁座/释放。
 *
 * 三者都在 /api/seat 下，但计划 3 配网关时只会放行 GET /api/seat/map/**，
 * 其余留给内网 —— 路径即边界，不靠请求头判断调用方是谁。
 */
@RestController
@RequestMapping("/api/seat")
public class SeatController {

    private final SeatMapService seatMapService;
    private final SeatLockService seatLockService;

    public SeatController(SeatMapService seatMapService, SeatLockService seatLockService) {
        this.seatMapService = seatMapService;
        this.seatLockService = seatLockService;
    }

    @GetMapping("/map/{scheduleId}")
    public Result<SeatMapResponse> map(@PathVariable Long scheduleId) {
        return Result.success(seatMapService.getMap(scheduleId));
    }

    @PostMapping("/lock")
    public Result<Void> lock(@Valid @RequestBody LockSeatRequest req) {
        seatLockService.lock(req.getScheduleId(), req.getSeatIds(), req.getOrderNo());
        return Result.success();
    }

    @PostMapping("/release")
    public Result<Void> release(@Valid @RequestBody LockSeatRequest req) {
        seatLockService.release(req.getScheduleId(), req.getSeatIds(), req.getOrderNo());
        return Result.success();
    }
}
