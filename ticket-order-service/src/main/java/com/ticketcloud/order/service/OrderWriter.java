package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.entity.OrderItem;
import com.ticketcloud.order.mapper.OrderItemMapper;
import com.ticketcloud.order.mapper.OrderMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * 订单的本地写入。
 *
 * 单独一个 bean 的唯一理由：让 @Transactional 真的生效。
 * 放在 OrderService 里就是同类内部调用，代理不会介入，注解形同虚设 ——
 * 而 Seata AT 要求「业务数据 + undo_log 同一个本地事务提交」，
 * 没有本地事务会破坏 AT 的补偿正确性。
 */
@Component
public class OrderWriter {

    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;

    public OrderWriter(OrderMapper orderMapper, OrderItemMapper orderItemMapper) {
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
    }

    @Transactional
    public void save(OrderEntity order, List<Long> seatIds, BigDecimal unitPrice) {
        orderMapper.insert(order);
        for (Long seatId : seatIds) {
            OrderItem item = new OrderItem();
            item.setOrderNo(order.getOrderNo());
            item.setSeatId(seatId);
            item.setPrice(unitPrice);
            orderItemMapper.insert(item);
        }
    }
}
