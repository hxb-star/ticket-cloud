package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.mapper.OrderMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class OrderTimeoutServiceTest {

    @Test
    void closes_each_expired_order() {
        OrderMapper mapper = mock(OrderMapper.class);
        OrderService orderService = mock(OrderService.class);

        OrderEntity a = new OrderEntity();
        a.setOrderNo("A");
        OrderEntity b = new OrderEntity();
        b.setOrderNo("B");
        when(mapper.selectList(any())).thenReturn(List.of(a, b));
        when(orderService.cancel(anyString(), anyString())).thenReturn(true);

        new OrderTimeoutService(mapper, orderService).closeExpiredOrders();

        verify(orderService).cancel("A", "TIMEOUT");
        verify(orderService).cancel("B", "TIMEOUT");
    }

    @Test
    void one_failure_does_not_stop_the_batch() {
        OrderMapper mapper = mock(OrderMapper.class);
        OrderService orderService = mock(OrderService.class);

        OrderEntity a = new OrderEntity();
        a.setOrderNo("A");
        OrderEntity b = new OrderEntity();
        b.setOrderNo("B");
        when(mapper.selectList(any())).thenReturn(List.of(a, b));
        when(orderService.cancel("A", "TIMEOUT")).thenThrow(new RuntimeException("boom"));
        when(orderService.cancel("B", "TIMEOUT")).thenReturn(true);

        new OrderTimeoutService(mapper, orderService).closeExpiredOrders();

        // A 抛异常后 B 仍必须被处理
        verify(orderService).cancel("B", "TIMEOUT");
    }
}
