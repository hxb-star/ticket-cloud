package com.ticketcloud.order.controller;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.order.service.OrderService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 服务间内部接口。
 *
 * 路径不在网关的路由表里（网关只转发 /api/**），所以外部用户访问不到；
 * 也不依赖 X-User-Id —— 调用方是 seat-service 的定时回收任务，没有用户上下文。
 * ⚠ 不要把这个类挪到 /api/order 下，否则会经由网关暴露给所有登录用户。
 */
@RestController
@RequestMapping("/internal/order")
public class InternalOrderController {

    /** 与 seat-service 回收任务的最大批次保持一致，防止单次请求过大。 */
    private static final int MAX_ORDER_NOS = 500;

    private final OrderService orderService;

    public InternalOrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping("/statuses")
    public Result<Map<String, String>> statuses(@RequestBody Map<String, List<String>> body) {
        List<String> orderNos = body.get("orderNos");
        if (orderNos == null || orderNos.isEmpty()) {
            return Result.success(Map.of());
        }
        if (orderNos.size() > MAX_ORDER_NOS) {
            throw new BusinessException(ResultCode.BAD_REQUEST,
                    "一次最多查询 " + MAX_ORDER_NOS + " 个订单");
        }
        return Result.success(orderService.findStatuses(orderNos));
    }
}
