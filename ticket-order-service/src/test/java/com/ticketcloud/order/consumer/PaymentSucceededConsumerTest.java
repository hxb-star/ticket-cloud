package com.ticketcloud.order.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.order.client.AccountClient;
import com.ticketcloud.order.service.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.support.Acknowledgment;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 支付消费状态机的护栏。
 *
 * 最重要的场景是 redelivery_after_deduct_failure_deducts_again：
 * 原实现下这条消息会被当成「重复消息」ack 掉，扣款永久丢失。
 */
class PaymentSucceededConsumerTest {

    private OrderService orderService;
    private AccountClient accountClient;
    private PaymentSucceededConsumer consumer;
    private Acknowledgment ack;

    @BeforeEach
    void setUp() {
        orderService = mock(OrderService.class);
        accountClient = mock(AccountClient.class);
        consumer = new PaymentSucceededConsumer(orderService, accountClient, new ObjectMapper());
        ack = mock(Acknowledgment.class);
    }

    private static String payload(String orderNo) {
        return """
                {"paymentNo":"P-1","orderNo":"%s","userId":1001,"amount":90.00}
                """.formatted(orderNo);
    }

    private void firstDeliveryWins() {
        when(orderService.markPaidUnsettled(eq("O-1"), any(LocalDateTime.class))).thenReturn(true);
    }

    @Test
    void first_delivery_transitions_to_unsettled_then_paid() throws Exception {
        firstDeliveryWins();
        when(accountClient.deduct(any())).thenReturn(Result.success());
        when(orderService.markSettled("O-1")).thenReturn(true);

        consumer.onPaymentSucceeded(payload("O-1"), ack);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(accountClient).deduct(body.capture());
        assertEquals("O-1", body.getValue().get("orderNo"));
        verify(orderService).markSettled("O-1");
        verify(ack).acknowledge();
    }

    @Test
    void redelivery_after_deduct_failure_deducts_again() throws Exception {
        // 第一次投递只推进到 PAID_UNSETTLED，扣款失败后消息重投。
        when(orderService.markPaidUnsettled(eq("O-1"), any(LocalDateTime.class))).thenReturn(false);
        when(orderService.findStatus("O-1")).thenReturn(OrderService.STATUS_PAID_UNSETTLED);
        when(accountClient.deduct(any())).thenReturn(Result.success());
        when(orderService.markSettled("O-1")).thenReturn(true);

        consumer.onPaymentSucceeded(payload("O-1"), ack);

        verify(accountClient).deduct(any());
        verify(orderService).markSettled("O-1");
        verify(ack).acknowledge();
    }

    @Test
    void duplicate_event_after_settlement_is_acked_without_deducting() throws Exception {
        when(orderService.markPaidUnsettled(eq("O-1"), any(LocalDateTime.class))).thenReturn(false);
        when(orderService.findStatus("O-1")).thenReturn(OrderService.STATUS_PAID);

        consumer.onPaymentSucceeded(payload("O-1"), ack);

        verify(accountClient, never()).deduct(any());
        verify(orderService, never()).markSettled(anyString());
        verify(ack).acknowledge();
    }

    @Test
    void completed_order_is_treated_as_settled() throws Exception {
        when(orderService.markPaidUnsettled(eq("O-1"), any(LocalDateTime.class))).thenReturn(false);
        when(orderService.findStatus("O-1")).thenReturn(OrderService.STATUS_COMPLETED);

        consumer.onPaymentSucceeded(payload("O-1"), ack);

        verify(accountClient, never()).deduct(any());
        verify(ack).acknowledge();
    }

    @Test
    void deduct_failure_propagates_without_ack() throws Exception {
        firstDeliveryWins();
        when(accountClient.deduct(any()))
                .thenReturn(Result.error(ResultCode.SERVICE_UNAVAILABLE));

        assertThrows(RuntimeException.class,
                () -> consumer.onPaymentSucceeded(payload("O-1"), ack));

        verify(orderService, never()).markSettled(anyString());
        verify(ack, never()).acknowledge();
    }

    @Test
    void cancelled_order_goes_to_dlt_instead_of_silent_ack() throws Exception {
        when(orderService.markPaidUnsettled(eq("O-1"), any(LocalDateTime.class))).thenReturn(false);
        when(orderService.findStatus("O-1")).thenReturn(OrderService.STATUS_CANCELLED);

        assertThrows(IllegalStateException.class,
                () -> consumer.onPaymentSucceeded(payload("O-1"), ack));

        verify(accountClient, never()).deduct(any());
        verify(ack, never()).acknowledge();
    }

    @Test
    void missing_order_goes_to_dlt() throws Exception {
        when(orderService.markPaidUnsettled(eq("O-1"), any(LocalDateTime.class))).thenReturn(false);
        when(orderService.findStatus("O-1")).thenReturn(null);

        assertThrows(IllegalStateException.class,
                () -> consumer.onPaymentSucceeded(payload("O-1"), ack));

        verify(ack, never()).acknowledge();
    }

    @Test
    void settle_failure_throws_and_does_not_ack() throws Exception {
        firstDeliveryWins();
        when(accountClient.deduct(any())).thenReturn(Result.success());
        when(orderService.markSettled("O-1")).thenReturn(false);

        assertThrows(IllegalStateException.class,
                () -> consumer.onPaymentSucceeded(payload("O-1"), ack));

        verify(ack, never()).acknowledge();
    }
}
