package com.ticketcloud.movie.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.dto.ScheduleDetail;
import com.ticketcloud.movie.entity.Schedule;
import com.ticketcloud.movie.service.ScheduleService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/schedule")
public class ScheduleController {

    private final ScheduleService scheduleService;

    public ScheduleController(ScheduleService scheduleService) {
        this.scheduleService = scheduleService;
    }

    @GetMapping("/list")
    public Result<List<Schedule>> list(@RequestParam Long movieId) {
        return Result.success(scheduleService.listByMovie(movieId));
    }

    /**
     * 场次详情。
     *
     * 这个端点是计划 4 里 Sentinel「热点参数限流」的落点：一部大片开票瞬间，
     * 所有请求都打在同一个 scheduleId 上。普通 QPS 限流会连带限死其他场次，
     * 热点参数限流只限这一个。此处先把它做成标准接口，限流后面再加。
     */
    @GetMapping("/{id}")
    public Result<ScheduleDetail> detail(@PathVariable Long id) {
        return Result.success(scheduleService.getDetail(id));
    }
}
