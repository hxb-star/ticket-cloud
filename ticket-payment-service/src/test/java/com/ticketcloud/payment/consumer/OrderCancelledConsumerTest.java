package com.ticketcloud.payment.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.WechatPayClient;
import com.ticketcloud.payment.wechat.WechatPayException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class OrderCancelledConsumerTest {

    private PaymentService paymentService;
    private WechatPayClient client;
    private Acknowledgment ack;
    private OrderCancelledConsumer consumer;

    @BeforeEach
    void setUp() {
        paymentService = mock(PaymentService.class);
        client = mock(WechatPayClient.class);
        ack = mock(Acknowledgment.class);
        consumer = new OrderCancelledConsumer(paymentService, client,
                new ObjectMapper(), new SimpleMeterRegistry());
    }

    private Payment payment() {
        Payment p = new Payment();
        p.setPaymentNo("PAY1");
        p.setOrderNo("O1");
        p.setAmount(new BigDecimal("90.00"));
        return p;
    }

    @Test
    void closes_active_payment() throws Exception {
        when(paymentService.findActiveInit("O1")).thenReturn(payment());

        consumer.onOrderCancelled("{\"orderNo\":\"O1\"}", ack);

        verify(client).close("PAY1");
        verify(paymentService).markClosed("PAY1", "CLOSED");
        verify(ack).acknowledge();
    }

    @Test
    void no_active_payment_is_acked_without_close() throws Exception {
        when(paymentService.findActiveInit("O1")).thenReturn(null);

        consumer.onOrderCancelled("{\"orderNo\":\"O1\"}", ack);

        verify(client, never()).close(anyString());
        verify(ack).acknowledge();
    }

    @Test
    void order_already_paid_is_acked_without_retry() throws Exception {
        when(paymentService.findActiveInit("O1")).thenReturn(payment());
        doThrow(new WechatPayException(400, "ORDERPAID", "订单已支付"))
                .when(client).close("PAY1");

        consumer.onOrderCancelled("{\"orderNo\":\"O1\"}", ack);

        verify(paymentService, never()).markClosed(anyString(), anyString());
        verify(ack).acknowledge();
    }

    @Test
    void other_errors_are_rethrown() {
        when(paymentService.findActiveInit("O1")).thenReturn(payment());
        doThrow(new WechatPayException(500, "SYSTEM_ERROR", "微信不可用"))
                .when(client).close("PAY1");

        assertThrows(WechatPayException.class,
                () -> consumer.onOrderCancelled("{\"orderNo\":\"O1\"}", ack));
        verify(ack, never()).acknowledge();
    }
}
