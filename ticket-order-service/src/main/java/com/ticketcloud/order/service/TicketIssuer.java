package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.entity.OrderItem;
import com.ticketcloud.order.entity.TicketEntity;
import com.ticketcloud.order.mapper.OrderItemMapper;
import com.ticketcloud.order.mapper.OrderMapper;
import com.ticketcloud.order.mapper.TicketMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 出票的本地写入：订单置 COMPLETED + 每个座位插一张票。
 *
 * 单独一个 bean 的唯一理由与 OrderWriter 相同：@Transactional 必须经过代理，
 * 同类内部调用不生效。状态推进与票据插入必须同一事务，
 * 否则会出现「已 COMPLETED 但没有票」的半成品。
 */
@Component
public class TicketIssuer {

    private static final String STATUS_VALID = "VALID";

    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final TicketMapper ticketMapper;

    public TicketIssuer(OrderMapper orderMapper,
                        OrderItemMapper orderItemMapper,
                        TicketMapper ticketMapper) {
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
        this.ticketMapper = ticketMapper;
    }

    /**
     * @return 本次生成的票据；空列表表示条件 UPDATE 未命中（已出票/已取消/不存在）。
     * @throws IllegalStateException 订单没有明细或订单快照缺失，抛异常让事务回滚并重试
     */
    @Transactional
    public List<TicketEntity> completeAndIssue(String orderNo, LocalDateTime paidAt) {
        if (orderMapper.complete(orderNo, paidAt) == 0) {
            return List.of();
        }

        OrderEntity order = orderMapper.findByOrderNo(orderNo);
        if (order == null) {
            throw new IllegalStateException("订单快照缺失，无法出票 orderNo=" + orderNo);
        }

        List<OrderItem> items = orderItemMapper.findByOrderNo(orderNo);
        if (items.isEmpty()) {
            throw new IllegalStateException("订单无明细，无法出票 orderNo=" + orderNo);
        }

        List<TicketEntity> tickets = new ArrayList<>(items.size());
        for (OrderItem item : items) {
            TicketEntity ticket = new TicketEntity();
            ticket.setTicketNo(generateTicketNo());
            ticket.setOrderNo(orderNo);
            ticket.setUserId(order.getUserId());
            ticket.setScheduleId(order.getScheduleId());
            ticket.setSeatId(item.getSeatId());
            ticket.setPrice(item.getPrice());
            ticket.setStatus(STATUS_VALID);
            ticket.setIssuedAt(paidAt);
            ticketMapper.insert(ticket);
            tickets.add(ticket);
        }
        return tickets;
    }

    /** 票号是凭证，用随机值而不是 orderNo+seatId 派生，避免被枚举。 */
    private String generateTicketNo() {
        return "T" + UUID.randomUUID().toString()
                .replace("-", "")
                .substring(0, 16)
                .toUpperCase();
    }
}
