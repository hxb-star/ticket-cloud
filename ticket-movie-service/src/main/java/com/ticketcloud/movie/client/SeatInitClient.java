package com.ticketcloud.movie.client;

import com.ticketcloud.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

@FeignClient(name = "ticket-seat-service")
public interface SeatInitClient {

    @PostMapping("/internal/seat/init")
    Result<Integer> init(@RequestBody Map<String, Object> body);
}
