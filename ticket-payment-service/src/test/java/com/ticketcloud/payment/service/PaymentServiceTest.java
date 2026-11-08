package com.ticketcloud.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.client.OrderClient;
import com.ticketcloud.payment.dto.OrderView;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import org.junit.jupiter.api.BeforeEach;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentServiceTest {

    private PaymentMapper paymentMapper;
    private OrderClient orderClient;
    private KafkaTemplate<String, String> kafka;
    private PaymentService paymentService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        paymentMapper = mock(PaymentMapper.class);
        orderClient = mock(OrderClient.class);
        kafka = mock(KafkaTemplate.class);
        paymentService = new PaymentService(
                paymentMapper, orderClient, kafka, new ObjectMapper(), 1.0,
                new SimpleMeterRegistry());
    }

    private OrderView order(String status) {
        OrderView o = new OrderView();
        o.setOrderNo("20261101120000ABCD");
        o.setUserId(1L);
        o.setTotalAmount(new BigDecimal("90.00"));
        o.setStatus(status);
        return o;
    }

    @Test
    void pay_rejects_unknown_order() {
        when(orderClient.getOrder("X")).thenReturn(Result.error(ResultCode.NOT_FOUND, "订单不存在"));

        assertThrows(BusinessException.class, () -> paymentService.pay(1L, "X", "MOCK"));
        verify(paymentMapper, never()).insert(any(Payment.class));
    }

    @Test
    void pay_rejects_order_that_is_not_pending() {
        when(orderClient.getOrder("20261101120000ABCD")).thenReturn(Result.success(order("PAID")));

        BusinessException e = assertThrows(BusinessException.class,
                () -> paymentService.pay(1L, "20261101120000ABCD", "MOCK"));
        assertTrue(e.getMessage().contains("状态"));
        verify(paymentMapper, never()).insert(any(Payment.class));
    }

    @Test
    void pay_writes_payment_and_publishes_event() {
        String orderNo = "20261101120000ABCD";
        when(orderClient.getOrder(orderNo)).thenReturn(Result.success(order("PENDING_PAYMENT")));

        paymentService.pay(1L, orderNo, "MOCK");

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentMapper).insert(captor.capture());
        Payment p = captor.getValue();
        assertEquals(orderNo, p.getOrderNo());
        assertEquals("SUCCESS", p.getStatus());
        assertEquals(0, new BigDecimal("90.00").compareTo(p.getAmount()));

        // 事件 key 必须是 orderNo，保证同一订单的消息落到同一分区、分区内有序；
        // 消息体是 JSON 字符串（不是对象），且必须含 orderNo 字段
        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq("ticket.payment.succeeded"), eq(orderNo), bodyCaptor.capture());
        assertTrue(bodyCaptor.getValue().contains("\"orderNo\":\"" + orderNo + "\""));
        assertTrue(bodyCaptor.getValue().contains("\"amount\":90.00"));
    }

    @Test
    void failed_channel_writes_failed_payment_and_publishes_nothing() {
        // 成功率 0 = 渠道总是失败
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> k0 = mock(KafkaTemplate.class);
        PaymentService failing = new PaymentService(
                paymentMapper, orderClient, k0, new ObjectMapper(), 0.0,
                new SimpleMeterRegistry());
        when(orderClient.getOrder("20260999999999AAAA")).thenReturn(
                Result.success(order("PENDING_PAYMENT")));

        BusinessException e = assertThrows(BusinessException.class,
                () -> failing.pay(1L, "20260999999999AAAA", "MOCK"));
        assertTrue(e.getMessage().contains("支付失败"));

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentMapper).insert(captor.capture());
        assertEquals("FAILED", captor.getValue().getStatus());
        verifyNoInteractions(k0);
    }
}
