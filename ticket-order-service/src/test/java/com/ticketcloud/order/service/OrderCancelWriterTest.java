package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderCompensation;
import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.mapper.OrderCompensationMapper;
import com.ticketcloud.order.mapper.OrderMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OrderCancelWriterTest {

    private OrderMapper orderMapper;
    private OrderCompensationMapper compensationMapper;
    private OrderCancelWriter writer;

    @BeforeEach
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        compensationMapper = mock(OrderCompensationMapper.class);
        writer = new OrderCancelWriter(orderMapper, compensationMapper);
    }

    @Test
    void returns_false_and_does_not_enqueue_when_order_is_not_pending() {
        when(orderMapper.markCancelled("O-1")).thenReturn(0);

        assertFalse(writer.cancelAndEnqueue(order()));

        verifyNoInteractions(compensationMapper);
    }

    @Test
    void enqueues_unfreeze_task_with_order_snapshot() {
        when(orderMapper.markCancelled("O-1")).thenReturn(1);
        when(compensationMapper.insert(any(OrderCompensation.class))).thenReturn(1);

        assertTrue(writer.cancelAndEnqueue(order()));

        ArgumentCaptor<OrderCompensation> captor =
                ArgumentCaptor.forClass(OrderCompensation.class);
        verify(compensationMapper).insert(captor.capture());
        OrderCompensation task = captor.getValue();
        assertEquals("O-1", task.getOrderNo());
        assertEquals(OrderCompensation.TYPE_UNFREEZE, task.getType());
        assertEquals(1L, task.getUserId());
        assertEquals(0, new BigDecimal("90.00").compareTo(task.getAmount()));
        assertEquals(OrderCompensation.STATUS_PENDING, task.getStatus());
        assertEquals(0, task.getAttempts());
        assertNotNull(task.getNextRetryAt());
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
