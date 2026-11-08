package com.ticketcloud.order.client;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.order.dto.ScheduleDetail;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "ticket-movie-service", fallbackFactory = MovieClientFallbackFactory.class)
public interface MovieClient {

    @GetMapping("/api/schedule/{id}")
    Result<ScheduleDetail> getSchedule(@PathVariable("id") Long id);
}
