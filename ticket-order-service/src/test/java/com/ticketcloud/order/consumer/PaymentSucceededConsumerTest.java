package com.ticketcloud.order.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.order.client.PaymentClient;
import com.ticketcloud.order.entity.TicketEntity;
import com.ticketcloud.order.service.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.support.Acknowledgment;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 支付消费状态机的护栏。
 *
 * 资金已经在微信侧收妥：能落单就推进 COMPLETED 并出票；订单已取消/不存在就自动退款；
 * 退款失败必须让消息重试，不能静默 ack。
 */
class PaymentSucceededConsumerTest {

    private OrderService orderService;
    private PaymentClient paymentClient;
    private PaymentSucceededConsumer consumer;
    private Acknowledgment ack;

    @BeforeEach
    void setUp() {
        orderService = mock(OrderService.class);
        paymentClient = mock(PaymentClient.class);
        consumer = new PaymentSucceededConsumer(orderService, paymentClient, new ObjectMapper());
        ack = mock(Acknowledgment.class);
    }

    private static String payload(String orderNo) {
        return """
                {"paymentNo":"P-1","orderNo":"%s","userId":1001,"amount":90.00}
                """.formatted(orderNo);
    }

    private static List<TicketEntity> tickets() {
        TicketEntity ticket = new TicketEntity();
        ticket.setTicketNo("T-1");
        ticket.setOrderNo("O-1");
        ticket.setUserId(1001L);
        ticket.setScheduleId(2L);
        ticket.setSeatId(11L);
        return List.of(ticket);
    }

    @Test
    void first_delivery_transitions_to_completed_and_issues_tickets() throws Exception {
        when(orderService.completeAndIssue(eq("O-1"), any(LocalDateTime.class))).thenReturn(tickets());

        consumer.onPaymentSucceeded(payload("O-1"), ack);

        verify(orderService).completeAndIssue(eq("O-1"), any(LocalDateTime.class));
        verifyNoInteractions(paymentClient);
        verify(ack).acknowledge();
    }

    @Test
    void duplicate_event_after_payment_is_acked() throws Exception {
        when(orderService.completeAndIssue(eq("O-1"), any(LocalDateTime.class))).thenReturn(List.of());
        when(orderService.findStatus("O-1")).thenReturn(OrderService.STATUS_PAID);

        consumer.onPaymentSucceeded(payload("O-1"), ack);

        verifyNoInteractions(paymentClient);
        verify(ack).acknowledge();
    }

    @Test
    void completed_order_is_treated_as_settled() throws Exception {
        when(orderService.completeAndIssue(eq("O-1"), any(LocalDateTime.class))).thenReturn(List.of());
        when(orderService.findStatus("O-1")).thenReturn(OrderService.STATUS_COMPLETED);

        consumer.onPaymentSucceeded(payload("O-1"), ack);

        verifyNoInteractions(paymentClient);
        verify(ack).acknowledge();
    }

    @Test
    @SuppressWarnings("unchecked")
    void cancelled_order_is_refunded_and_marked_refunded() throws Exception {
        when(orderService.completeAndIssue(eq("O-1"), any(LocalDateTime.class))).thenReturn(List.of());
        when(orderService.findStatus("O-1")).thenReturn(OrderService.STATUS_CANCELLED);
        when(paymentClient.refund(any())).thenReturn(Result.success());
        when(orderService.markRefunded("O-1")).thenReturn(true);

        consumer.onPaymentSucceeded(payload("O-1"), ack);

        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(paymentClient).refund(body.capture());
        assertEquals("P-1", body.getValue().get("paymentNo"));
        verify(orderService).markRefunded("O-1");
        verify(ack).acknowledge();
    }

    @Test
    void missing_order_is_refunded_without_touching_order_status() throws Exception {
        when(orderService.completeAndIssue(eq("O-1"), any(LocalDateTime.class))).thenReturn(List.of());
        when(orderService.findStatus("O-1")).thenReturn(null);
        when(paymentClient.refund(any())).thenReturn(Result.success());

        consumer.onPaymentSucceeded(payload("O-1"), ack);

        verify(paymentClient).refund(any());
        verify(orderService, never()).markRefunded(any());
        verify(ack).acknowledge();
    }

    @Test
    void refund_failure_propagates_without_ack() throws Exception {
        when(orderService.completeAndIssue(eq("O-1"), any(LocalDateTime.class))).thenReturn(List.of());
        when(orderService.findStatus("O-1")).thenReturn(OrderService.STATUS_CANCELLED);
        when(paymentClient.refund(any()))
                .thenReturn(Result.error(ResultCode.SERVICE_UNAVAILABLE, "payment down"));

        assertThrows(RuntimeException.class,
                () -> consumer.onPaymentSucceeded(payload("O-1"), ack));

        verify(orderService, never()).markRefunded(any());
        verify(ack, never()).acknowledge();
    }

    @Test
    void unknown_order_status_goes_to_dlt() throws Exception {
        when(orderService.completeAndIssue(eq("O-1"), any(LocalDateTime.class))).thenReturn(List.of());
        when(orderService.findStatus("O-1")).thenReturn("PENDING_PAYMENT");

        assertThrows(IllegalStateException.class,
                () -> consumer.onPaymentSucceeded(payload("O-1"), ack));

        verifyNoInteractions(paymentClient);
        verify(ack, never()).acknowledge();
    }

    @Test
    void event_without_payment_no_goes_to_dlt() throws Exception {
        when(orderService.completeAndIssue(eq("O-1"), any(LocalDateTime.class))).thenReturn(List.of());
        when(orderService.findStatus("O-1")).thenReturn(OrderService.STATUS_CANCELLED);

        String payload = """
                {"orderNo":"O-1","userId":1001,"amount":90.00}
                """;

        assertThrows(IllegalStateException.class,
                () -> consumer.onPaymentSucceeded(payload, ack));

        verifyNoInteractions(paymentClient);
        verify(ack, never()).acknowledge();
    }
}
