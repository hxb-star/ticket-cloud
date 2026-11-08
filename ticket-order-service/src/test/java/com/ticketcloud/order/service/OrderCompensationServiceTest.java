package com.ticketcloud.order.service;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.order.client.AccountClient;
import com.ticketcloud.order.config.OrderCompensationProperties;
import com.ticketcloud.order.entity.OrderCompensation;
import com.ticketcloud.order.mapper.OrderCompensationMapper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OrderCompensationServiceTest {

    private OrderCompensationMapper compensationMapper;
    private AccountClient accountClient;
    private OrderCompensationProperties props;
    private SimpleMeterRegistry meterRegistry;
    private OrderCompensationService service;

    @BeforeEach
    void setUp() {
        compensationMapper = mock(OrderCompensationMapper.class);
        accountClient = mock(AccountClient.class);
        props = new OrderCompensationProperties();
        meterRegistry = new SimpleMeterRegistry();
        service = new OrderCompensationService(
                compensationMapper, accountClient, props, meterRegistry);
    }

    @Test
    void execute_does_nothing_when_there_is_no_pending_task() {
        when(compensationMapper.selectPending("O-1", OrderCompensation.TYPE_UNFREEZE))
                .thenReturn(null);

        service.execute("O-1");

        verifyNoInteractions(accountClient);
    }

    @Test
    void executeOne_success_marks_done() {
        when(accountClient.unfreeze(any())).thenReturn(Result.success());

        service.executeOne(task(1L, "O-1", 0));

        verify(compensationMapper).markDone(1L);
        verify(compensationMapper, never())
                .reschedule(anyLong(), anyInt(), any(), any());
        assertEquals(1.0, meterRegistry.find("ticket.order.compensation")
                .tag("result", "success").counter().count(), 0.0001);
    }

    @Test
    @SuppressWarnings("unchecked")
    void executeOne_uses_snapshot_user_and_amount() {
        when(accountClient.unfreeze(any())).thenReturn(Result.success());

        service.executeOne(task(1L, "O-1", 0));

        ArgumentCaptor<Map<String, Object>> body =
                ArgumentCaptor.forClass(Map.class);
        verify(accountClient).unfreeze(body.capture());
        assertEquals(1L, body.getValue().get("userId"));
        assertEquals(new BigDecimal("100.00"), body.getValue().get("amount"));
        assertEquals("O-1", body.getValue().get("orderNo"));
    }

    @Test
    void executeOne_failure_reschedules_with_initial_backoff() {
        when(accountClient.unfreeze(any())).thenReturn(
                Result.error(ResultCode.SERVICE_UNAVAILABLE, "account down"));

        service.executeOne(task(1L, "O-1", 0));

        ArgumentCaptor<LocalDateTime> next = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(compensationMapper).reschedule(
                eq(1L), eq(1), next.capture(), contains("account down"));
        long seconds = Duration.between(LocalDateTime.now(), next.getValue()).getSeconds();
        assertTrue(seconds >= 7 && seconds <= 13,
                "首次重试应约为 10 秒后，实际为 " + seconds + " 秒");
        verify(compensationMapper, never()).markDone(anyLong());
        assertEquals(1.0, meterRegistry.find("ticket.order.compensation")
                .tag("result", "retry").counter().count(), 0.0001);
    }

    @Test
    void executeOne_second_failure_uses_longer_backoff() {
        when(accountClient.unfreeze(any())).thenReturn(
                Result.error(ResultCode.SERVICE_UNAVAILABLE, "account down"));

        service.executeOne(task(1L, "O-1", 1));

        ArgumentCaptor<LocalDateTime> next = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(compensationMapper).reschedule(
                eq(1L), eq(2), next.capture(), contains("account down"));
        long seconds = Duration.between(LocalDateTime.now(), next.getValue()).getSeconds();
        assertTrue(seconds >= 17 && seconds <= 23,
                "第二次重试应约为 20 秒后，实际为 " + seconds + " 秒");
    }

    @Test
    void scan_isolates_one_failure_from_the_rest() {
        OrderCompensation a = task(1L, "A", 0);
        OrderCompensation b = task(2L, "B", 0);
        when(compensationMapper.selectDue(any(), anyInt())).thenReturn(List.of(a, b));
        when(compensationMapper.selectOldestPendingCreatedAt()).thenReturn(null);
        when(accountClient.unfreeze(any())).thenAnswer(inv -> {
            Map<String, Object> body = inv.getArgument(0);
            if ("A".equals(body.get("orderNo"))) {
                throw new RuntimeException("boom");
            }
            return Result.<Void>success();
        });

        service.scan();

        verify(compensationMapper).reschedule(eq(1L), eq(1), any(), contains("boom"));
        verify(compensationMapper).markDone(2L);
    }

    @Test
    void scan_updates_pending_age_gauge() {
        when(compensationMapper.selectDue(any(), anyInt())).thenReturn(List.of());
        when(compensationMapper.selectOldestPendingCreatedAt())
                .thenReturn(LocalDateTime.now().minusSeconds(120));

        service.scan();

        Gauge gauge = meterRegistry
                .find("ticket.order.compensation.pending.age.seconds").gauge();
        assertNotNull(gauge);
        assertTrue(gauge.value() >= 119,
                "积压时长应约为 120 秒，实际为 " + gauge.value());
    }

    private static OrderCompensation task(Long id, String orderNo, int attempts) {
        OrderCompensation task = new OrderCompensation();
        task.setId(id);
        task.setOrderNo(orderNo);
        task.setType(OrderCompensation.TYPE_UNFREEZE);
        task.setUserId(1L);
        task.setAmount(new BigDecimal("100.00"));
        task.setStatus(OrderCompensation.STATUS_PENDING);
        task.setAttempts(attempts);
        return task;
    }
}
