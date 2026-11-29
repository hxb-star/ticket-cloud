package com.ticketcloud.order.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.order.client.MovieClient;
import com.ticketcloud.order.client.SeatClient;
import com.ticketcloud.order.config.ChaosProperties;
import com.ticketcloud.order.config.OrderProperties;
import com.ticketcloud.order.dto.CreateOrderRequest;
import com.ticketcloud.order.dto.ScheduleDetail;
import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.entity.OrderItem;
import com.ticketcloud.order.entity.TicketEntity;
import com.ticketcloud.order.mapper.OrderItemMapper;
import com.ticketcloud.order.mapper.OrderMapper;
import com.ticketcloud.order.messaging.OrderTimeoutPublisher;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OrderServiceTest {

    /**
     * 纯单元测试没有 MyBatis 启动流程，lambdaUpdate 解析列名需要 TableInfo 缓存。
     * 只初始化一次，避免每个测试重复注册。
     */
    @BeforeAll
    static void initMybatisPlusTableInfo() {
        if (TableInfoHelper.getTableInfo(OrderEntity.class) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                    OrderEntity.class);
        }
    }

    private OrderMapper orderMapper;
    private OrderItemMapper orderItemMapper;
    private SeatClient seatClient;
    private MovieClient movieClient;
    private RedissonClient redisson;
    private RLock lock;
    private KafkaTemplate<String, String> kafka;
    private OrderTimeoutPublisher timeoutPublisher;
    private OrderCancelWriter cancelWriter;
    private TicketIssuer ticketIssuer;
    private SimpleMeterRegistry meterRegistry;
    private OrderService orderService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        orderItemMapper = mock(OrderItemMapper.class);
        seatClient = mock(SeatClient.class);
        movieClient = mock(MovieClient.class);
        redisson = mock(RedissonClient.class);
        lock = mock(RLock.class);
        kafka = mock(KafkaTemplate.class);
        timeoutPublisher = mock(OrderTimeoutPublisher.class);
        cancelWriter = mock(OrderCancelWriter.class);
        ticketIssuer = mock(TicketIssuer.class);
        meterRegistry = new SimpleMeterRegistry();

        when(redisson.getLock(anyString())).thenReturn(lock);
        try {
            when(lock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(true);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
        when(lock.isHeldByCurrentThread()).thenReturn(true);

        // 模拟 MyBatis-Plus 的行为：insert 后把自增 id 回填到实体上。
        when(orderMapper.insert(any(OrderEntity.class))).thenAnswer(inv -> {
            inv.getArgument(0, OrderEntity.class).setId(1L);
            return 1;
        });

        OrderProperties props = new OrderProperties();
        props.setTimeoutMinutes(15);
        props.setMaxPendingPerUser(1);

        ChaosProperties chaos = new ChaosProperties();
        chaos.setFailAfterSeatLock(false);

        // OrderWriter 用真实的（它只是转发给 mock 的 mapper），
        // 这样 @Transactional 的语义不参与测试，但「调了几次 insert」仍然可验证
        OrderWriter orderWriter = new OrderWriter(orderMapper, orderItemMapper);
        orderService = new OrderService(orderMapper, seatClient, movieClient,
                redisson, kafka, new ObjectMapper(), props, chaos, orderWriter, timeoutPublisher,
                cancelWriter, ticketIssuer, meterRegistry);
    }

    private ScheduleDetail schedule() {
        ScheduleDetail d = new ScheduleDetail();
        d.setScheduleId(1L);
        d.setMovieTitle("星际穿越");
        d.setPrice(new BigDecimal("45.00"));
        return d;
    }

    private CreateOrderRequest request() {
        CreateOrderRequest r = new CreateOrderRequest();
        r.setScheduleId(1L);
        r.setSeatIds(List.of(101L, 102L));
        return r;
    }

    @Test
    void create_rejects_when_user_already_has_a_pending_order() {
        when(orderMapper.selectCount(any())).thenReturn(1L);

        BusinessException e = assertThrows(BusinessException.class,
                () -> orderService.create(1L, request()));
        assertTrue(e.getMessage().contains("未支付"));
        verifyNoInteractions(seatClient);
    }

    @Test
    void create_computes_total_from_schedule_price_times_seat_count() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(Result.success());

        orderService.create(1L, request());

        ArgumentCaptor<OrderEntity> captor = ArgumentCaptor.forClass(OrderEntity.class);
        verify(orderMapper).insert(captor.capture());
        assertEquals(0, new BigDecimal("90.00").compareTo(captor.getValue().getTotalAmount()));
        assertEquals("PENDING_PAYMENT", captor.getValue().getStatus());
        // 两个座位 → 两条明细
        verify(orderItemMapper, times(2)).insert(any(OrderItem.class));
    }

    @Test
    void create_publishes_order_created_after_success() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(Result.success());

        orderService.create(1L, request());

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq("ticket.order.created"), anyString(), body.capture());
        assertTrue(body.getValue().contains("ORDER_CREATED"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void create_passes_the_generated_order_no_to_seat_lock() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(Result.success());

        orderService.create(1L, request());

        ArgumentCaptor<OrderEntity> orderCaptor = ArgumentCaptor.forClass(OrderEntity.class);
        verify(orderMapper).insert(orderCaptor.capture());
        ArgumentCaptor<Map<String, Object>> lockCaptor =
                ArgumentCaptor.forClass(Map.class);
        verify(seatClient).lock(lockCaptor.capture());

        assertEquals(orderCaptor.getValue().getOrderNo(),
                lockCaptor.getValue().get("orderNo"));
    }

    @Test
    void create_schedules_delayed_close_after_success() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(Result.success());

        orderService.create(1L, request());

        // 定时消息的投递时刻必须跟 ticket.order.timeout-minutes 一致，
        // 写死别的值会让订单在错误的时刻被关闭。
        ArgumentCaptor<LocalDateTime> expireAt = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(timeoutPublisher).schedule(anyString(), expireAt.capture());
        long minutes = Duration.between(LocalDateTime.now(), expireAt.getValue()).toMinutes();
        assertTrue(minutes >= 14 && minutes <= 15,
                "expireAt 应约为 15 分钟后，实际为 " + minutes + " 分钟");
    }

    @Test
    void create_propagates_when_seat_lock_fails_without_manual_compensation() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(
                Result.error(ResultCode.SEAT_OCCUPIED, "座位已被占用"));

        assertThrows(BusinessException.class, () -> orderService.create(1L, request()));

        // 回滚交给 Seata，这里不再手动 release/delete。
        // 这两条断言就是「补偿逻辑已移除」的证据 —— 将来有人把补偿加回来，测试会失败。
        verify(seatClient, never()).release(any());
        verify(orderMapper, never()).deleteById(anyLong());
        verifyNoInteractions(kafka);
    }

    @Test
    void chaos_switch_throws_after_seat_lock() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(Result.success());

        ChaosProperties chaos = new ChaosProperties();
        chaos.setFailAfterSeatLock(true);
        OrderWriter writer = new OrderWriter(orderMapper, orderItemMapper);
        OrderService withChaos = new OrderService(orderMapper, seatClient,
                movieClient, redisson, kafka, new ObjectMapper(),
                new OrderProperties(), chaos, writer, timeoutPublisher,
                cancelWriter, ticketIssuer, meterRegistry);

        BusinessException e = assertThrows(BusinessException.class,
                () -> withChaos.create(1L, request()));
        assertTrue(e.getMessage().contains("混沌演练"));
    }

    @Test
    void create_releases_the_user_lock_in_all_cases() {
        when(orderMapper.selectCount(any())).thenReturn(1L);

        assertThrows(BusinessException.class, () -> orderService.create(1L, request()));

        verify(lock).unlock();
    }

    @Test
    void create_rejects_when_the_user_lock_cannot_be_acquired() throws Exception {
        when(lock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(false);

        assertThrows(BusinessException.class, () -> orderService.create(1L, request()));
        verifyNoInteractions(movieClient, seatClient);
    }

    @Test
    void create_rejects_unknown_schedule() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(
                Result.error(ResultCode.NOT_FOUND, "场次不存在"));

        assertThrows(BusinessException.class, () -> orderService.create(1L, request()));
        verify(orderMapper, never()).insert(any(OrderEntity.class));
    }

    @Test
    void findStatuses_returns_status_map() {
        OrderEntity paid = new OrderEntity();
        paid.setOrderNo("A");
        paid.setStatus(OrderService.STATUS_PAID);
        OrderEntity cancelled = new OrderEntity();
        cancelled.setOrderNo("B");
        cancelled.setStatus(OrderService.STATUS_CANCELLED);

        when(orderMapper.selectStatuses(any())).thenReturn(List.of(paid, cancelled));

        Map<String, String> result = orderService.findStatuses(List.of("A", "B"));

        assertEquals(OrderService.STATUS_PAID, result.get("A"));
        assertEquals(OrderService.STATUS_CANCELLED, result.get("B"));
    }

    @Test
    void findStatuses_empty_input_returns_empty_without_query() {
        assertTrue(orderService.findStatuses(List.of()).isEmpty());
        assertTrue(orderService.findStatuses(null).isEmpty());

        verify(orderMapper, never()).selectStatuses(any());
    }

    // ---------- markRefunded ----------

    @Test
    void markRefunded_moves_cancelled_order_to_refunded() {
        when(orderMapper.update(isNull(), any())).thenReturn(1);

        assertTrue(orderService.markRefunded("O-1"));
    }

    @Test
    void markRefunded_returns_false_when_condition_update_misses() {
        when(orderMapper.update(isNull(), any())).thenReturn(0);

        assertFalse(orderService.markRefunded("O-1"));
    }

    // ---------- cancel ----------

    @Test
    void cancel_returns_false_when_order_does_not_exist() {
        when(orderMapper.selectOne(any())).thenReturn(null);

        assertFalse(orderService.cancel("O-1", "USER"));
        verifyNoInteractions(cancelWriter, seatClient);
    }

    @Test
    void cancel_returns_false_without_side_effects_when_order_is_already_final() {
        OrderEntity order = pendingOrder();
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(cancelWriter.markCancelled(order)).thenReturn(false);

        assertFalse(orderService.cancel("O-1", "USER"));
        verifyNoInteractions(seatClient);
        verify(kafka, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void cancel_releases_seat_and_publishes_event() {
        OrderEntity order = pendingOrder();
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(cancelWriter.markCancelled(order)).thenReturn(true);
        when(seatClient.release(any())).thenReturn(Result.success());

        assertTrue(orderService.cancel("O-1", "USER"));

        verify(seatClient).release(any());
        verify(kafka).send(eq("ticket.order.cancelled"), eq("O-1"), anyString());
    }

    @Test
    void cancel_returns_true_when_seat_release_fails() {
        OrderEntity order = pendingOrder();
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(cancelWriter.markCancelled(order)).thenReturn(true);
        when(seatClient.release(any())).thenReturn(
                Result.error(ResultCode.SERVICE_UNAVAILABLE, "seat down"));

        // 订单已经关闭，座位由回收任务兜底；不能因为释放失败让调用方重试取消
        assertTrue(orderService.cancel("O-1", "TIMEOUT"));
    }

    // ---------- cancelByUser ----------

    @Test
    void cancelByUser_cancels_pending_order_of_the_owner() {
        OrderEntity order = pendingOrder();
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(cancelWriter.markCancelled(order)).thenReturn(true);
        when(seatClient.release(any())).thenReturn(Result.success());

        assertDoesNotThrow(() -> orderService.cancelByUser(1L, "O-1"));

        verify(seatClient).release(any());
        verify(kafka).send(eq("ticket.order.cancelled"), eq("O-1"), anyString());
    }

    @Test
    void cancelByUser_rejects_missing_order() {
        when(orderMapper.selectOne(any())).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> orderService.cancelByUser(1L, "O-1"));

        assertEquals(ResultCode.NOT_FOUND, ex.getResultCode());
        verifyNoInteractions(cancelWriter, seatClient);
    }

    @Test
    void cancelByUser_rejects_other_users_order() {
        OrderEntity order = pendingOrder();
        order.setUserId(2L);
        when(orderMapper.selectOne(any())).thenReturn(order);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> orderService.cancelByUser(1L, "O-1"));

        assertEquals(ResultCode.FORBIDDEN, ex.getResultCode());
        verifyNoInteractions(cancelWriter, seatClient);
    }

    @Test
    void cancelByUser_rejects_paid_order() {
        OrderEntity order = pendingOrder();
        order.setStatus(OrderService.STATUS_PAID);
        when(orderMapper.selectOne(any())).thenReturn(order);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> orderService.cancelByUser(1L, "O-1"));

        assertEquals(ResultCode.BAD_REQUEST, ex.getResultCode());
        verifyNoInteractions(cancelWriter, seatClient);
    }

    @Test
    void cancelByUser_rejects_already_cancelled_order() {
        OrderEntity order = pendingOrder();
        order.setStatus(OrderService.STATUS_CANCELLED);
        when(orderMapper.selectOne(any())).thenReturn(order);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> orderService.cancelByUser(1L, "O-1"));

        assertEquals(ResultCode.BAD_REQUEST, ex.getResultCode());
        verifyNoInteractions(cancelWriter, seatClient);
    }

    @Test
    void cancelByUser_fails_when_status_changes_between_check_and_update() {
        OrderEntity order = pendingOrder();
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(cancelWriter.markCancelled(order)).thenReturn(false);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> orderService.cancelByUser(1L, "O-1"));

        assertEquals(ResultCode.BAD_REQUEST, ex.getResultCode());
        verifyNoInteractions(seatClient);
    }

    // ---------- completeAndIssue ----------

    @Test
    void complete_and_issue_publishes_tickets_issued_event() {
        TicketEntity ticket = new TicketEntity();
        ticket.setTicketNo("T-1");
        ticket.setOrderNo("O-1");
        ticket.setUserId(1001L);
        ticket.setScheduleId(1L);
        ticket.setSeatId(11L);
        ticket.setIssuedAt(LocalDateTime.now());
        when(ticketIssuer.completeAndIssue(eq("O-1"), any(LocalDateTime.class)))
                .thenReturn(List.of(ticket));

        List<TicketEntity> tickets = orderService.completeAndIssue("O-1", LocalDateTime.now());

        assertEquals(1, tickets.size());
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq(OrderService.TOPIC_TICKETS_ISSUED), eq("O-1"), payload.capture());
        assertTrue(payload.getValue().contains("\"event\":\"TICKETS_ISSUED\""));
        assertTrue(payload.getValue().contains("\"ticketNos\":[\"T-1\"]"));
        assertEquals(1.0, meterRegistry.counter("ticket.tickets.issued").count());
    }

    @Test
    void no_event_is_published_when_no_ticket_was_issued() {
        when(ticketIssuer.completeAndIssue(eq("O-1"), any(LocalDateTime.class)))
                .thenReturn(List.of());

        assertTrue(orderService.completeAndIssue("O-1", LocalDateTime.now()).isEmpty());

        verify(kafka, never()).send(anyString(), anyString(), anyString());
    }

    private static OrderEntity pendingOrder() {
        OrderEntity order = new OrderEntity();
        order.setOrderNo("O-1");
        order.setUserId(1L);
        order.setScheduleId(1L);
        order.setSeatIds("[101,102]");
        order.setTotalAmount(new BigDecimal("90.00"));
        order.setStatus(OrderService.STATUS_PENDING);
        return order;
    }
}
