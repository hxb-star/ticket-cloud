package com.ticketcloud.order.controller;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.order.dto.CreateOrderRequest;
import com.ticketcloud.order.dto.OrderResponse;
import com.ticketcloud.order.service.OrderService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/order")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    public Result<OrderResponse> create(@Valid @RequestBody CreateOrderRequest req,
                                        HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(orderService.create(userId, req));
    }

    @GetMapping("/{orderNo}")
    public Result<OrderResponse> detail(@PathVariable String orderNo, HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(orderService.getByOrderNo(userId, orderNo));
    }

    /** 用户主动取消待支付订单。归属校验在 service 层，不能直接暴露内部 cancel(orderNo)。 */
    @PostMapping("/{orderNo}/cancel")
    public Result<Void> cancel(@PathVariable String orderNo, HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        orderService.cancelByUser(userId, orderNo);
        return Result.success();
    }

    /** 字面量路径 /my 比 /{orderNo} 更具体，Spring 会优先匹配它 */
    @GetMapping("/my")
    public Result<List<OrderResponse>> myOrders(HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(orderService.listByUser(userId));
    }
}
