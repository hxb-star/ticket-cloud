package com.ticketcloud.order.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.order.messaging.OrderTimeoutPayload;
import com.ticketcloud.order.service.OrderService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.rocketmq.client.apis.consumer.ConsumeResult;
import org.apache.rocketmq.client.apis.message.MessageId;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

/**
 * 消费语义的护栏：终态返回 SUCCESS、异常返回 FAILURE、提前到达让位给扫表。
 * 这些分支错了，要么重复消息永远重试到 DLQ，要么订单被提前关闭。
 */
class OrderTimeoutMessageListenerTest {

    private OrderService orderService;
    private ObjectMapper objectMapper;
    private OrderTimeoutMessageListener listener;

    @BeforeEach
    void setUp() {
        orderService = mock(OrderService.class);
        objectMapper = new ObjectMapper();
        listener = new OrderTimeoutMessageListener(
                orderService, objectMapper, new SimpleMeterRegistry());
    }

    private MessageView message(String orderNo, long expireAtEpochMilli) throws Exception {
        MessageView view = mock(MessageView.class);
        MessageId id = mock(MessageId.class);
        when(id.toString()).thenReturn("msg-1");
        when(view.getMessageId()).thenReturn(id);

        String body = objectMapper.writeValueAsString(
                new OrderTimeoutPayload(orderNo, expireAtEpochMilli));
        when(view.getBody()).thenReturn(ByteBuffer.wrap(body.getBytes(StandardCharsets.UTF_8)));
        return view;
    }

    @Test
    void closes_expired_order_and_acknowledges() throws Exception {
        when(orderService.cancel("A", "TIMEOUT")).thenReturn(true);

        ConsumeResult result = listener.consume(
                message("A", System.currentTimeMillis() - 1000));

        assertEquals(ConsumeResult.SUCCESS, result);
        verify(orderService).cancel("A", "TIMEOUT");
    }

    @Test
    void already_paid_or_cancelled_order_is_acknowledged_not_retried() throws Exception {
        when(orderService.cancel("A", "TIMEOUT")).thenReturn(false);

        ConsumeResult result = listener.consume(
                message("A", System.currentTimeMillis() - 1000));

        assertEquals(ConsumeResult.SUCCESS, result);
    }

    @Test
    void processing_error_returns_failure_so_rocketmq_retries() throws Exception {
        when(orderService.cancel("A", "TIMEOUT")).thenThrow(new RuntimeException("db down"));

        ConsumeResult result = listener.consume(
                message("A", System.currentTimeMillis() - 1000));

        assertEquals(ConsumeResult.FAILURE, result);
    }

    @Test
    void early_message_is_skipped_and_left_to_the_scheduler() throws Exception {
        ConsumeResult result = listener.consume(
                message("A", System.currentTimeMillis() + 60_000));

        assertEquals(ConsumeResult.SUCCESS, result);
        verifyNoInteractions(orderService);
    }

    @Test
    void malformed_body_returns_failure() {
        MessageView view = mock(MessageView.class);
        MessageId id = mock(MessageId.class);
        when(id.toString()).thenReturn("msg-2");
        when(view.getMessageId()).thenReturn(id);
        when(view.getBody()).thenReturn(
                ByteBuffer.wrap("not-json".getBytes(StandardCharsets.UTF_8)));

        assertEquals(ConsumeResult.FAILURE, listener.consume(view));
    }
}
