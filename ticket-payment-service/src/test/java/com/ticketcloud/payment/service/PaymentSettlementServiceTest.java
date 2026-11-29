package com.ticketcloud.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.ticketcloud.payment.wechat.WechatPayException;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentSettlementServiceTest {

    private PaymentService paymentService;
    private PaymentMapper paymentMapper;
    private KafkaTemplate<String, String> kafka;
    private PaymentSettlementService settlement;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        paymentService = mock(PaymentService.class);
        paymentMapper = mock(PaymentMapper.class);
        kafka = mock(KafkaTemplate.class);

        WechatPayProperties props = new WechatPayProperties();
        props.setAppId("wx-app");
        props.setMchId("1900000001");

        settlement = new PaymentSettlementService(paymentService, paymentMapper, kafka,
                new ObjectMapper(), props, new SimpleMeterRegistry());

        lenient().when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
    }

    private Payment payment(String status, boolean eventPublished) {
        Payment p = new Payment();
        p.setPaymentNo("PAY1");
        p.setOrderNo("O1");
        p.setUserId(1L);
        p.setAmount(new BigDecimal("90.00"));
        p.setStatus(status);
        p.setEventPublished(eventPublished);
        p.setPaidAt(LocalDateTime.now());
        return p;
    }

    private WechatTransaction successTx(int total) {
        WechatTransaction tx = new WechatTransaction();
        tx.setAppid("wx-app");
        tx.setMchid("1900000001");
        tx.setOutTradeNo("PAY1");
        tx.setTransactionId("TX1");
        tx.setTradeState("SUCCESS");
        tx.setAmount(new WechatTransaction.Amount(total, "CNY"));
        return tx;
    }

    @Test
    @SuppressWarnings("unchecked")
    void settles_init_payment_and_publishes_event() {
        Payment init = payment("INIT", false);
        Payment after = payment("SUCCESS", false);
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(init, after);

        settlement.settle(successTx(9000));

        verify(paymentMapper, atLeastOnce()).update(any(Payment.class), any());
        verify(kafka).send(eq("ticket.payment.succeeded"), eq("O1"), anyString());
        verify(paymentMapper, times(2)).update(any(Payment.class), any());
    }

    @Test
    void rejects_amount_mismatch() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("INIT", false));

        WechatPayException e = assertThrows(WechatPayException.class,
                () -> settlement.settle(successTx(1)));
        assertEquals(400, e.getHttpStatus());
        verify(kafka, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void does_not_republish_when_event_already_published() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("SUCCESS", true));

        settlement.settle(successTx(9000));

        verify(kafka, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void kafka_failure_propagates_and_does_not_mark_published() {
        Payment init = payment("INIT", false);
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(init);
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("kafka down")));

        assertThrows(WechatPayException.class, () -> settlement.settle(successTx(9000)));

        // 只允许出现状态更新，不允许出现 event_published=true 的更新
        verify(paymentMapper, times(1)).update(any(Payment.class), any());
    }

    @Test
    void closed_payment_late_success_is_corrected() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("CLOSED", false));

        settlement.settle(successTx(9000));

        verify(paymentMapper, atLeastOnce()).update(any(Payment.class), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void republish_sends_event_when_not_published() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("SUCCESS", false));

        settlement.republishIfNeeded("PAY1");

        verify(kafka).send(eq("ticket.payment.succeeded"), eq("O1"), anyString());
        verify(paymentMapper).update(any(Payment.class), any());
    }

    @Test
    void republish_skips_when_already_published() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("SUCCESS", true));

        settlement.republishIfNeeded("PAY1");

        verify(kafka, never()).send(anyString(), anyString(), anyString());
        verify(paymentMapper, never()).update(any(Payment.class), any());
    }
}
