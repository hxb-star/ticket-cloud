package com.ticketcloud.order.client;

import com.ticketcloud.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

/**
 * 用 Map 传请求体而不是共享 DTO —— 理由见 ScheduleDetail 的注释。
 * 字段名必须与 seat-service 的 LockSeatRequest 完全一致：scheduleId / seatIds / orderNo。
 *
 * 注意：namespace 里的 name 必须和 Nacos 注册的服务名（spring.application.name）
 * 完全一致。写错一个字母，症状是启动正常、调用时报 No instances available。
 */
@FeignClient(name = "ticket-seat-service", fallbackFactory = SeatClientFallbackFactory.class)
public interface SeatClient {

    @PostMapping("/api/seat/lock")
    Result<Void> lock(@RequestBody Map<String, Object> body);

    @PostMapping("/api/seat/release")
    Result<Void> release(@RequestBody Map<String, Object> body);
}
