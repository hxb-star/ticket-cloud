package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.mapper.OrderMapper;
import org.springframework.stereotype.Component;

/**
 * 订单取消的本地写入：状态置 CANCELLED。
 *
 * 单独一个 bean 保持与 OrderWriter 对称，也方便将来在这里加取消相关的本地写。
 * 资金侧只有微信支付渠道，取消后由 payment-service 消费 order.cancelled 关单，
 * 不再产生「解冻余额」补偿任务。
 */
@Component
public class OrderCancelWriter {

    private final OrderMapper orderMapper;

    public OrderCancelWriter(OrderMapper orderMapper) {
        this.orderMapper = orderMapper;
    }

    /**
     * @return true = 本次调用成功关闭订单；
     *         false = 订单已支付/已取消，条件 UPDATE 没有命中。
     */
    public boolean markCancelled(OrderEntity order) {
        return orderMapper.markCancelled(order.getOrderNo()) > 0;
    }
}
