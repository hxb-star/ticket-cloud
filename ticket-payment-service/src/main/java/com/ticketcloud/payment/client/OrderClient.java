package com.ticketcloud.payment.client;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.payment.dto.OrderView;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * 查询订单详情。
 *
 * order-service 的这个接口要求 X-User-Id 请求头。ticket-common 的
 * FeignTraceInterceptor 会自动把当前请求的身份透传下去 —— 所以不需要额外处理。
 * 如果没有它，这里会一律 401。
 */
@FeignClient(name = "ticket-order-service")
public interface OrderClient {

    @GetMapping("/api/order/{orderNo}")
    Result<OrderView> getOrder(@PathVariable("orderNo") String orderNo);
}
