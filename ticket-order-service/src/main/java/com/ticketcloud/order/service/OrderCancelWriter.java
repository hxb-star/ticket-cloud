package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderCompensation;
import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.mapper.OrderCompensationMapper;
import com.ticketcloud.order.mapper.OrderMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 订单取消的本地写入：状态置 CANCELLED + 补偿任务入队。
 *
 * 单独一个 bean 的唯一理由是让 @Transactional 生效 —— OrderService 内部
 * 自调用不会经过代理，注解会静默失效（与 OrderWriter 同理）。
 *
 * 两条写必须在同一个本地事务里：
 * - 订单变成 CANCELLED 却没有补偿任务 = 余额永久冻结；
 * - 有任务但订单没取消 = 可能给仍在支付的订单解冻。
 */
@Component
public class OrderCancelWriter {

    private final OrderMapper orderMapper;
    private final OrderCompensationMapper compensationMapper;

    public OrderCancelWriter(OrderMapper orderMapper,
                             OrderCompensationMapper compensationMapper) {
        this.orderMapper = orderMapper;
        this.compensationMapper = compensationMapper;
    }

    /**
     * @return true = 本次调用成功关闭订单并写入补偿任务；
     *         false = 订单已支付/已取消，条件 UPDATE 没有命中。
     */
    @Transactional
    public boolean cancelAndEnqueue(OrderEntity order) {
        int rows = orderMapper.markCancelled(order.getOrderNo());
        if (rows == 0) {
            return false;
        }

        OrderCompensation task = new OrderCompensation();
        task.setOrderNo(order.getOrderNo());
        task.setType(OrderCompensation.TYPE_UNFREEZE);
        task.setUserId(order.getUserId());
        task.setAmount(order.getTotalAmount());
        task.setStatus(OrderCompensation.STATUS_PENDING);
        task.setAttempts(0);
        task.setNextRetryAt(LocalDateTime.now());
        compensationMapper.insert(task);
        return true;
    }
}
