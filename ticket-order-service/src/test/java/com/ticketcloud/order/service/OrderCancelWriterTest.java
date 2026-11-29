package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.mapper.OrderMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderCancelWriterTest {

    private OrderMapper orderMapper;
    private OrderCancelWriter writer;

    @BeforeEach
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        writer = new OrderCancelWriter(orderMapper);
    }

    @Test
    void returns_false_when_order_is_not_pending() {
        when(orderMapper.markCancelled("O-1")).thenReturn(0);

        assertFalse(writer.markCancelled(order()));
    }

    @Test
    void returns_true_when_order_was_cancelled() {
        when(orderMapper.markCancelled("O-1")).thenReturn(1);

        assertTrue(writer.markCancelled(order()));

        verify(orderMapper).markCancelled("O-1");
    }

    private static OrderEntity order() {
        OrderEntity order = new OrderEntity();
        order.setOrderNo("O-1");
        order.setUserId(1L);
        order.setTotalAmount(new BigDecimal("90.00"));
        order.setStatus(OrderService.STATUS_PENDING);
        return order;
    }
}
