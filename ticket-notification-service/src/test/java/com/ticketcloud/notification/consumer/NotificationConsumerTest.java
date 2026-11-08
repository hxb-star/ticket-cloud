package com.ticketcloud.notification.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RList;
import org.redisson.api.RedissonClient;
import org.springframework.kafka.support.Acknowledgment;

import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class NotificationConsumerTest {

    /** RList.size() 返回 int，不是 long —— 写成 thenReturn(1L) 编译不过 */
    @Test
    void order_created_is_written_to_notification_log() throws Exception {
        RedissonClient redisson = mock(RedissonClient.class);
        @SuppressWarnings("unchecked")
        RList<String> list = mock(RList.class);
        @SuppressWarnings("unchecked")
        RBucket<String> bucket = mock(RBucket.class);

        when(redisson.<String>getList("notification:log")).thenReturn(list);
        when(redisson.<String>getBucket("notify:dedupe:ORDER_CREATED:N1")).thenReturn(bucket);
        // trySet 返回 true = 第一次见到这条事件
        when(bucket.trySet(eq("1"), eq(24L), eq(TimeUnit.HOURS))).thenReturn(true);
        when(list.size()).thenReturn(1);

        Acknowledgment ack = mock(Acknowledgment.class);
        new NotificationConsumer(redisson, new ObjectMapper())
                .onOrderCreated("{\"orderNo\":\"N1\"}", ack);

        verify(list).add(anyString());
        verify(list, never()).remove(anyInt());
        verify(ack).acknowledge();
    }

    @Test
    void log_is_trimmed_when_it_exceeds_the_cap() throws Exception {
        RedissonClient redisson = mock(RedissonClient.class);
        @SuppressWarnings("unchecked")
        RList<String> list = mock(RList.class);
        @SuppressWarnings("unchecked")
        RBucket<String> bucket = mock(RBucket.class);

        when(redisson.<String>getList("notification:log")).thenReturn(list);
        when(redisson.<String>getBucket("notify:dedupe:TICKET_ISSUED:N2")).thenReturn(bucket);
        when(bucket.trySet(anyString(), anyLong(), any(TimeUnit.class))).thenReturn(true);
        // 第一次读到 101（超限），裁剪一次后读到 100（停止）
        when(list.size()).thenReturn(101, 100);

        Acknowledgment ack = mock(Acknowledgment.class);
        new NotificationConsumer(redisson, new ObjectMapper())
                .onPaymentSucceeded("{\"orderNo\":\"N2\"}", ack);

        verify(list).remove(0);
        verify(ack).acknowledge();
    }

    @Test
    void duplicate_event_is_skipped_and_still_acked() throws Exception {
        RedissonClient redisson = mock(RedissonClient.class);
        @SuppressWarnings("unchecked")
        RBucket<String> bucket = mock(RBucket.class);
        when(redisson.<String>getBucket("notify:dedupe:TICKET_ISSUED:N3")).thenReturn(bucket);
        // trySet 返回 false = 这条事件已经处理过
        when(bucket.trySet(anyString(), anyLong(), any(TimeUnit.class))).thenReturn(false);

        Acknowledgment ack = mock(Acknowledgment.class);
        new NotificationConsumer(redisson, new ObjectMapper())
                .onPaymentSucceeded("{\"orderNo\":\"N3\"}", ack);

        // 重复消息不是失败，必须 ack，否则会被无限重投
        verify(ack).acknowledge();
        verify(redisson, never()).getList(anyString());
    }
}
