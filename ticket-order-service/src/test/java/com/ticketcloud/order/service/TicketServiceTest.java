package com.ticketcloud.order.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.order.dto.TicketResponse;
import com.ticketcloud.order.entity.TicketEntity;
import com.ticketcloud.order.mapper.TicketMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TicketServiceTest {

    private TicketMapper ticketMapper;
    private OrderService orderService;
    private TicketService ticketService;

    @BeforeEach
    void setUp() {
        ticketMapper = mock(TicketMapper.class);
        orderService = mock(OrderService.class);
        ticketService = new TicketService(ticketMapper, orderService);
    }

    @Test
    void lists_current_user_tickets() {
        when(ticketMapper.findByUserId(1L)).thenReturn(List.of(ticket()));

        List<TicketResponse> result = ticketService.listByUser(1L);

        assertEquals(1, result.size());
        assertEquals("T-1", result.get(0).getTicketNo());
        assertEquals(new BigDecimal("45.00"), result.get(0).getPrice());
        verify(ticketMapper).findByUserId(1L);
    }

    @Test
    void order_query_checks_ownership_before_reading_tickets() {
        ticketService.listByOrder(1L, "O-1");

        InOrder inOrder = inOrder(orderService, ticketMapper);
        inOrder.verify(orderService).getByOrderNo(1L, "O-1");
        inOrder.verify(ticketMapper).findByOrderNo("O-1");
    }

    @Test
    void foreign_order_propagates_forbidden_without_querying_tickets() {
        doThrow(new BusinessException(ResultCode.FORBIDDEN, "无权查看该订单"))
                .when(orderService).getByOrderNo(2L, "O-1");

        assertThrows(BusinessException.class,
                () -> ticketService.listByOrder(2L, "O-1"));

        verifyNoInteractions(ticketMapper);
    }

    private static TicketEntity ticket() {
        TicketEntity ticket = new TicketEntity();
        ticket.setTicketNo("T-1");
        ticket.setOrderNo("O-1");
        ticket.setUserId(1L);
        ticket.setScheduleId(2L);
        ticket.setSeatId(11L);
        ticket.setPrice(new BigDecimal("45.00"));
        ticket.setStatus("VALID");
        ticket.setIssuedAt(LocalDateTime.now());
        return ticket;
    }
}
