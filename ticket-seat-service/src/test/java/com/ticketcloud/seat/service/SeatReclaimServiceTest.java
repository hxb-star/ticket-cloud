package com.ticketcloud.seat.service;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.seat.client.OrderStatusClient;
import com.ticketcloud.seat.config.SeatLockProperties;
import com.ticketcloud.seat.entity.Seat;
import com.ticketcloud.seat.mapper.SeatMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 纯 Mockito：不连库、不连 Redis、不启 Spring 上下文。
 *
 * 重点覆盖「按订单状态分流」和「失败不能污染其他分组」——
 * 这两类错误分别会误释放已售座位、让一笔坏数据卡住整个回收任务。
 */
class SeatReclaimServiceTest {

    private static final Long SCHEDULE = 1L;

    private SeatMapper seatMapper;
    private SeatLockService seatLockService;
    private OrderStatusClient orderStatusClient;
    private SeatLockProperties props;
    private SimpleMeterRegistry meterRegistry;
    private SeatReclaimService service;

    @BeforeEach
    void setUp() {
        seatMapper = mock(SeatMapper.class);
        seatLockService = mock(SeatLockService.class);
        orderStatusClient = mock(OrderStatusClient.class);
        props = new SeatLockProperties();
        props.getReclaim().setEnabled(true);
        props.getReclaim().setGraceMinutes(1);
        props.getReclaim().setBatchSize(100);
        meterRegistry = new SimpleMeterRegistry();
        service = new SeatReclaimService(seatMapper, seatLockService,
                orderStatusClient, props, meterRegistry);
    }

    private Seat seat(Long id, Long scheduleId, String orderNo) {
        Seat s = new Seat();
        s.setId(id);
        s.setScheduleId(scheduleId);
        s.setOrderNo(orderNo);
        s.setStatus(1);
        return s;
    }

    private double counter(String result) {
        return meterRegistry.counter("ticket.seat.reclaim", "result", result).count();
    }

    @Test
    void cancelled_order_releases_seats() {
        when(seatMapper.selectExpiredLocks(any(), anyInt()))
                .thenReturn(List.of(seat(101L, SCHEDULE, "A")));
        when(orderStatusClient.statuses(any()))
                .thenReturn(Result.success(Map.of("A", "CANCELLED")));

        service.reclaimExpiredLocks();

        verify(seatLockService).release(SCHEDULE, List.of(101L), "A");
        verify(seatMapper, never()).markSold(anyLong(), anyString(), anyList());
        assertEquals(1.0, counter("released"));
    }

    @Test
    void refunded_order_releases_seats() {
        when(seatMapper.selectExpiredLocks(any(), anyInt()))
                .thenReturn(List.of(seat(101L, SCHEDULE, "A")));
        when(orderStatusClient.statuses(any()))
                .thenReturn(Result.success(Map.of("A", "REFUNDED")));

        service.reclaimExpiredLocks();

        verify(seatLockService).release(SCHEDULE, List.of(101L), "A");
    }

    @Test
    void paid_order_marks_seats_sold() {
        when(seatMapper.selectExpiredLocks(any(), anyInt()))
                .thenReturn(List.of(seat(101L, SCHEDULE, "A")));
        when(orderStatusClient.statuses(any()))
                .thenReturn(Result.success(Map.of("A", "PAID")));

        service.reclaimExpiredLocks();

        verify(seatMapper).markSold(SCHEDULE, "A", List.of(101L));
        verify(seatLockService, never()).release(anyLong(), anyList(), anyString());
        assertEquals(1.0, counter("sold"));
    }

    @Test
    void paid_unsettled_order_marks_seats_sold() {
        // 钱已到账、扣款未完成：座位不能再释放，否则占位过期后会超卖。
        when(seatMapper.selectExpiredLocks(any(), anyInt()))
                .thenReturn(List.of(seat(101L, SCHEDULE, "A")));
        when(orderStatusClient.statuses(any()))
                .thenReturn(Result.success(Map.of("A", "PAID_UNSETTLED")));

        service.reclaimExpiredLocks();

        verify(seatMapper).markSold(SCHEDULE, "A", List.of(101L));
        verify(seatLockService, never()).release(anyLong(), anyList(), anyString());
        assertEquals(1.0, counter("sold"));
    }

    @Test
    void pending_order_is_skipped() {
        when(seatMapper.selectExpiredLocks(any(), anyInt()))
                .thenReturn(List.of(seat(101L, SCHEDULE, "A")));
        when(orderStatusClient.statuses(any()))
                .thenReturn(Result.success(Map.of("A", "PENDING_PAYMENT")));

        service.reclaimExpiredLocks();

        verify(seatLockService, never()).release(anyLong(), anyList(), anyString());
        verify(seatMapper, never()).markSold(anyLong(), anyString(), anyList());
        assertEquals(1.0, counter("skipped_pending_payment"));
    }

    @Test
    void missing_order_is_skipped() {
        when(seatMapper.selectExpiredLocks(any(), anyInt()))
                .thenReturn(List.of(seat(101L, SCHEDULE, "A")));
        when(orderStatusClient.statuses(any())).thenReturn(Result.success(Map.of()));

        service.reclaimExpiredLocks();

        verify(seatLockService, never()).release(anyLong(), anyList(), anyString());
        verify(seatMapper, never()).markSold(anyLong(), anyString(), anyList());
        assertEquals(1.0, counter("skipped_missing"));
    }

    @Test
    void order_service_exception_skips_whole_batch() {
        when(seatMapper.selectExpiredLocks(any(), anyInt()))
                .thenReturn(List.of(seat(101L, SCHEDULE, "A")));
        when(orderStatusClient.statuses(any()))
                .thenThrow(new RuntimeException("connect timed out"));

        service.reclaimExpiredLocks();

        verify(seatLockService, never()).release(anyLong(), anyList(), anyString());
        verify(seatMapper, never()).markSold(anyLong(), anyString(), anyList());
        assertEquals(1.0, counter("query_error"));
    }

    @Test
    void order_service_error_result_skips_whole_batch() {
        when(seatMapper.selectExpiredLocks(any(), anyInt()))
                .thenReturn(List.of(seat(101L, SCHEDULE, "A")));
        when(orderStatusClient.statuses(any())).thenReturn(
                Result.<Map<String, String>>error(ResultCode.SERVICE_UNAVAILABLE, "down"));

        service.reclaimExpiredLocks();

        verify(seatLockService, never()).release(anyLong(), anyList(), anyString());
        verify(seatMapper, never()).markSold(anyLong(), anyString(), anyList());
        assertEquals(1.0, counter("query_error"));
    }

    @Test
    void seats_are_grouped_by_order_and_queried_once() {
        when(seatMapper.selectExpiredLocks(any(), anyInt())).thenReturn(List.of(
                seat(101L, SCHEDULE, "A"),
                seat(102L, SCHEDULE, "A"),
                seat(201L, 2L, "B")));
        when(orderStatusClient.statuses(any()))
                .thenReturn(Result.success(Map.of("A", "CANCELLED", "B", "CANCELLED")));

        service.reclaimExpiredLocks();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> body =
                ArgumentCaptor.forClass((Class<Map<String, Object>>) (Class<?>) Map.class);
        verify(orderStatusClient, times(1)).statuses(body.capture());
        @SuppressWarnings("unchecked")
        List<String> orderNos = (List<String>) body.getValue().get("orderNos");
        assertEquals(2, orderNos.size());
        assertTrue(orderNos.containsAll(List.of("A", "B")));

        verify(seatLockService).release(SCHEDULE, List.of(101L, 102L), "A");
        verify(seatLockService).release(2L, List.of(201L), "B");
    }

    @Test
    void one_group_failure_does_not_block_others() {
        when(seatMapper.selectExpiredLocks(any(), anyInt())).thenReturn(List.of(
                seat(101L, SCHEDULE, "A"),
                seat(201L, 2L, "B")));
        when(orderStatusClient.statuses(any()))
                .thenReturn(Result.success(Map.of("A", "CANCELLED", "B", "CANCELLED")));
        doThrow(new RuntimeException("db down"))
                .when(seatLockService).release(SCHEDULE, List.of(101L), "A");

        service.reclaimExpiredLocks();

        verify(seatLockService).release(2L, List.of(201L), "B");
        assertEquals(1.0, counter("group_error"));
        assertEquals(1.0, counter("released"));
    }

    @Test
    void empty_scan_does_not_call_order_service() {
        when(seatMapper.selectExpiredLocks(any(), anyInt())).thenReturn(List.of());

        service.reclaimExpiredLocks();

        verifyNoInteractions(orderStatusClient, seatLockService);
    }

    @Test
    void seat_without_order_no_is_skipped() {
        when(seatMapper.selectExpiredLocks(any(), anyInt()))
                .thenReturn(List.of(seat(101L, SCHEDULE, null)));

        service.reclaimExpiredLocks();

        verifyNoInteractions(orderStatusClient, seatLockService);
        assertEquals(1.0, counter("skipped_orphan"));
    }

    @Test
    void disabled_reclaim_does_nothing() {
        props.getReclaim().setEnabled(false);

        service.reclaimExpiredLocks();

        verifyNoInteractions(seatMapper, orderStatusClient, seatLockService);
    }
}
