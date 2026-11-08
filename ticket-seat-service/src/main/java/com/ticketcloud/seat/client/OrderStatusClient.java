package com.ticketcloud.seat.client;

import com.ticketcloud.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

/**
 * 反向查询订单状态，只给座位回收任务用。
 *
 * 走的是 order-service 的 /internal/** 路径 —— 网关不路由它，
 * 因此不会被外部用户调用；也不依赖 X-User-Id。
 */
@FeignClient(name = "ticket-order-service",
        fallbackFactory = OrderStatusClientFallbackFactory.class)
public interface OrderStatusClient {

    /** body: {"orderNos": ["...", "..."]}，返回 orderNo → status。 */
    @PostMapping("/internal/order/statuses")
    Result<Map<String, String>> statuses(@RequestBody Map<String, Object> body);
}
