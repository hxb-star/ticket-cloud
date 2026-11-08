package com.ticketcloud.seat.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.seat.config.SeatLockProperties;
import com.ticketcloud.seat.mapper.SeatMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 不连 Redis、不连库 —— RedissonClient / RBucket / SeatMapper 全部 mock。
 *
 * 注意 bucket 的 mock 是【有状态的】：trySet 成功会改变 get 的返回值，
 * delete 会清空。这不是过度设计 —— SeatLockService 的「删前核对 value」
 * 这个安全检查，只有 mock 具备真实 Redis 的读写语义才测得到。
 * 用无状态的 thenReturn 写，那个检查永远是空跑。
 */
class SeatLockServiceTest {

    private RedissonClient redisson;
    private SeatMapper seatMapper;
    private SeatLockService seatLockService;

    private static final Long SCHEDULE = 1L;
    private static final String ORDER = "20261101120000ABCD";

    @BeforeEach
    void setUp() {
        redisson = mock(RedissonClient.class);
        seatMapper = mock(SeatMapper.class);

        SeatLockProperties props = new SeatLockProperties();
        props.setLockTtlMinutes(15);

        seatLockService = new SeatLockService(redisson, seatMapper, props);
    }

    /**
     * 一个有状态的 bucket，模拟 Redis 的 SET NX PX 语义：
     * 只有当前为空时 trySet 才成功；成功后 get 返回写入的值；delete 清空。
     */
    private RBucket<String> fakeBucket(String initialValue) {
        AtomicReference<String> value = new AtomicReference<>(initialValue);
        @SuppressWarnings("unchecked")
        RBucket<String> b = mock(RBucket.class);

        when(b.get()).thenAnswer(inv -> value.get());
        when(b.trySet(anyString(), anyLong(), any(TimeUnit.class)))
                .thenAnswer(inv -> value.compareAndSet(null, inv.getArgument(0)));
        when(b.delete()).thenAnswer(inv -> {
            boolean had = value.get() != null;
            value.set(null);
            return had;
        });
        return b;
    }

    @Test
    void lock_succeeds_when_all_seats_are_free() {
        // 注意：fakeBucket 必须在 when(...) 【外面】先建好。
        // 写成 when(...).thenReturn(fakeBucket(null)) 会抛 UnfinishedStubbingException ——
        // fakeBucket 内部在 stub 另一个 mock，而外层的 when 还没结束。
        RBucket<String> b1 = fakeBucket(null);
        RBucket<String> b2 = fakeBucket(null);
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(redisson.<String>getBucket("seat:occupy:1:102")).thenReturn(b2);
        when(seatMapper.lockSeats(eq(SCHEDULE), anyList(), eq(ORDER), any())).thenReturn(2);

        assertDoesNotThrow(() -> seatLockService.lock(SCHEDULE, List.of(101L, 102L), ORDER));
        verify(seatMapper).lockSeats(eq(SCHEDULE), anyList(), eq(ORDER), any());
    }

    @Test
    void lock_rolls_back_already_acquired_seats_when_one_is_taken() {
        // 第一个座位抢到，第二个被别人占了 —— 必须把第一个释放掉
        RBucket<String> b1 = fakeBucket(null);
        RBucket<String> b2 = fakeBucket("SOMEONE_ELSE");
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(redisson.<String>getBucket("seat:occupy:1:102")).thenReturn(b2);

        BusinessException e = assertThrows(BusinessException.class,
                () -> seatLockService.lock(SCHEDULE, List.of(101L, 102L), ORDER));
        assertTrue(e.getMessage().contains("已被占用"));

        // 关键断言：已占的那个必须被清掉，否则座位会被幽灵占住
        assertNull(b1.get(), "101 的占位应该已被回滚");
        // 而且绝不能去写库
        verify(seatMapper, never()).lockSeats(any(), anyList(), anyString(), any());
    }

    @Test
    void lock_rolls_back_redis_when_db_update_affected_fewer_rows() {
        // Redis 占位都成功，但数据库只有 1 个座位真的可售（另一个已售出）
        RBucket<String> b1 = fakeBucket(null);
        RBucket<String> b2 = fakeBucket(null);
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(redisson.<String>getBucket("seat:occupy:1:102")).thenReturn(b2);
        when(seatMapper.lockSeats(eq(SCHEDULE), anyList(), eq(ORDER), any())).thenReturn(1);

        assertThrows(BusinessException.class,
                () -> seatLockService.lock(SCHEDULE, List.of(101L, 102L), ORDER));

        assertNull(b1.get(), "101 的占位应该已被回滚");
        assertNull(b2.get(), "102 的占位应该已被回滚");
    }

    @Test
    void lock_is_idempotent_for_the_same_order() {
        // 两个座位都已经是本订单占的 —— 应跳过 trySet，不报错，值保持不变
        RBucket<String> b1 = fakeBucket(ORDER);
        RBucket<String> b2 = fakeBucket(ORDER);
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(redisson.<String>getBucket("seat:occupy:1:102")).thenReturn(b2);
        when(seatMapper.lockSeats(eq(SCHEDULE), anyList(), eq(ORDER), any())).thenReturn(2);

        assertDoesNotThrow(() -> seatLockService.lock(SCHEDULE, List.of(101L, 102L), ORDER));

        verify(b1, never()).trySet(anyString(), anyLong(), any());
        verify(b2, never()).trySet(anyString(), anyLong(), any());
        assertEquals(ORDER, b1.get(), "幂等调用不应把占位弄丢");
    }

    @Test
    void release_deletes_redis_keys_and_updates_db() {
        RBucket<String> b1 = fakeBucket(ORDER);
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(seatMapper.releaseSeats(eq(SCHEDULE), anyList(), eq(ORDER))).thenReturn(1);

        seatLockService.release(SCHEDULE, List.of(101L), ORDER);

        assertNull(b1.get());
        verify(seatMapper).releaseSeats(eq(SCHEDULE), anyList(), eq(ORDER));
    }

    @Test
    void release_does_not_delete_a_key_held_by_another_order() {
        // 该座位的 Redis 占位已经属于别人（比如本订单 TTL 到期后被别人抢走）
        RBucket<String> b1 = fakeBucket("SOMEONE_ELSE");
        when(redisson.<String>getBucket("seat:occupy:1:101")).thenReturn(b1);
        when(seatMapper.releaseSeats(eq(SCHEDULE), anyList(), eq(ORDER))).thenReturn(0);

        seatLockService.release(SCHEDULE, List.of(101L), ORDER);

        // 删别人的占位 = 把别人正在买的座位弄没了
        assertEquals("SOMEONE_ELSE", b1.get(), "不该动别人的占位");
        verify(b1, never()).delete();
    }

    @Test
    void lock_rejects_empty_seat_list() {
        assertThrows(BusinessException.class,
                () -> seatLockService.lock(SCHEDULE, List.of(), ORDER));
        verifyNoInteractions(redisson);
    }
}
