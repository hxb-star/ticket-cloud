package com.ticketcloud.order.service;

import com.ticketcloud.order.dto.TicketResponse;
import com.ticketcloud.order.entity.TicketEntity;
import com.ticketcloud.order.mapper.TicketMapper;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class TicketService {

    private final TicketMapper ticketMapper;
    private final OrderService orderService;

    public TicketService(TicketMapper ticketMapper, OrderService orderService) {
        this.ticketMapper = ticketMapper;
        this.orderService = orderService;
    }

    public List<TicketResponse> listByUser(Long userId) {
        return ticketMapper.findByUserId(userId).stream()
                .map(TicketService::toResponse)
                .toList();
    }

    /**
     * 复用订单查询做归属校验：不存在 404、非本人 403，与订单接口语义一致。
     * 校验通过后再读票据，避免票据接口变成越权查询入口。
     */
    public List<TicketResponse> listByOrder(Long userId, String orderNo) {
        orderService.getByOrderNo(userId, orderNo);
        return ticketMapper.findByOrderNo(orderNo).stream()
                .map(TicketService::toResponse)
                .toList();
    }

    private static TicketResponse toResponse(TicketEntity ticket) {
        TicketResponse r = new TicketResponse();
        r.setTicketNo(ticket.getTicketNo());
        r.setOrderNo(ticket.getOrderNo());
        r.setScheduleId(ticket.getScheduleId());
        r.setSeatId(ticket.getSeatId());
        r.setPrice(ticket.getPrice());
        r.setStatus(ticket.getStatus());
        r.setIssuedAt(ticket.getIssuedAt());
        return r;
    }
}
