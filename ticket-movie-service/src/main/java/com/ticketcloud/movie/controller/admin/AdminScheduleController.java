package com.ticketcloud.movie.controller.admin;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.dto.AdminScheduleView;
import com.ticketcloud.movie.dto.ScheduleUpsertRequest;
import com.ticketcloud.movie.entity.Schedule;
import com.ticketcloud.movie.service.ScheduleService;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/admin/schedule")
public class AdminScheduleController {

    private final ScheduleService scheduleService;

    public AdminScheduleController(ScheduleService scheduleService) {
        this.scheduleService = scheduleService;
    }

    @GetMapping("/list")
    public Result<List<AdminScheduleView>> list(
            @RequestParam(required = false) Long movieId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) Integer status) {
        return Result.success(scheduleService.listAll(movieId, date, status));
    }

    @PostMapping
    public Result<Schedule> create(@Valid @RequestBody ScheduleUpsertRequest req) {
        return Result.success(scheduleService.create(req));
    }

    @PutMapping("/{id}")
    public Result<Schedule> update(@PathVariable Long id,
                                   @Valid @RequestBody ScheduleUpsertRequest req) {
        return Result.success(scheduleService.update(id, req));
    }

    @PatchMapping("/{id}/status")
    public Result<Void> updateStatus(@PathVariable Long id,
                                     @RequestParam Integer status) {
        scheduleService.updateStatus(id, status);
        return Result.success();
    }
}
