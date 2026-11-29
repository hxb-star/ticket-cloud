package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.entity.OrderItem;
import com.ticketcloud.order.entity.TicketEntity;
import com.ticketcloud.order.mapper.OrderItemMapper;
import com.ticketcloud.order.mapper.OrderMapper;
import com.ticketcloud.order.mapper.TicketMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class TicketIssuerTest {

    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 11, 29, 20, 0);

    private OrderMapper orderMapper;
    private OrderItemMapper orderItemMapper;
    private TicketMapper ticketMapper;
    private TicketIssuer issuer;

    @BeforeEach
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        orderItemMapper = mock(OrderItemMapper.class);
        ticketMapper = mock(TicketMapper.class);
        issuer = new TicketIssuer(orderMapper, orderItemMapper, ticketMapper);
    }

    @Test
    void issues_one_ticket_per_order_item() {
        when(orderMapper.complete(eq("O-1"), any(LocalDateTime.class))).thenReturn(1);
        when(orderMapper.findByOrderNo("O-1")).thenReturn(order());
        when(orderItemMapper.findByOrderNo("O-1"))
                .thenReturn(List.of(item(11L, "45.00"), item(12L, "45.00")));

        List<TicketEntity> tickets = issuer.completeAndIssue("O-1", PAID_AT);

        assertEquals(2, tickets.size());
        ArgumentCaptor<TicketEntity> captor = ArgumentCaptor.forClass(TicketEntity.class);
        verify(ticketMapper, times(2)).insert(captor.capture());

        Set<Long> seatIds = captor.getAllValues().stream()
                .map(TicketEntity::getSeatId)
                .collect(Collectors.toSet());
        assertEquals(Set.of(11L, 12L), seatIds);
        assertTrue(captor.getAllValues().stream()
                .allMatch(t -> t.getTicketNo().startsWith("T")));
        assertTrue(captor.getAllValues().stream()
                .allMatch(t -> "VALID".equals(t.getStatus())));
        assertTrue(captor.getAllValues().stream()
                .allMatch(t -> PAID_AT.equals(t.getIssuedAt())));
        assertEquals(1L, captor.getAllValues().get(0).getUserId());
        assertEquals(2L, captor.getAllValues().get(0).getScheduleId());
    }

    @Test
    void returns_empty_without_inserting_when_status_update_misses() {
        when(orderMapper.complete(eq("O-1"), any(LocalDateTime.class))).thenReturn(0);

        List<TicketEntity> tickets = issuer.completeAndIssue("O-1", PAID_AT);

        assertTrue(tickets.isEmpty());
        verifyNoInteractions(ticketMapper);
    }

    @Test
    void throws_when_order_has_no_items() {
        when(orderMapper.complete(eq("O-1"), any(LocalDateTime.class))).thenReturn(1);
        when(orderMapper.findByOrderNo("O-1")).thenReturn(order());
        when(orderItemMapper.findByOrderNo("O-1")).thenReturn(List.of());

        assertThrows(IllegalStateException.class,
                () -> issuer.completeAndIssue("O-1", PAID_AT));

        verifyNoInteractions(ticketMapper);
    }

    private static OrderEntity order() {
        OrderEntity order = new OrderEntity();
        order.setOrderNo("O-1");
        order.setUserId(1L);
        order.setScheduleId(2L);
        order.setStatus(OrderService.STATUS_PENDING);
        return order;
    }

    private static OrderItem item(Long seatId, String price) {
        OrderItem item = new OrderItem();
        item.setOrderNo("O-1");
        item.setSeatId(seatId);
        item.setPrice(new BigDecimal(price));
        return item;
    }
}
