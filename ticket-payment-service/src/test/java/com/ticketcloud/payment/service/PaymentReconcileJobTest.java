package com.ticketcloud.payment.service;

import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.wechat.WechatPayClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentReconcileJobTest {

    private PaymentService paymentService;
    private WechatPayClient client;
    private PaymentSettlementService settlement;
    private PaymentRefundService refundService;
    private PaymentReconcileJob job;

    @BeforeEach
    void setUp() {
        paymentService = mock(PaymentService.class);
        client = mock(WechatPayClient.class);
        settlement = mock(PaymentSettlementService.class);
        refundService = mock(PaymentRefundService.class);
        job = new PaymentReconcileJob(paymentService, client, settlement,
                refundService, new SimpleMeterRegistry());
    }

    private Payment payment(String no) {
        Payment p = new Payment();
        p.setPaymentNo(no);
        p.setAmount(new BigDecimal("90.00"));
        return p;
    }

    private WechatTransaction tx(String no, String state) {
        WechatTransaction tx = new WechatTransaction();
        tx.setOutTradeNo(no);
        tx.setTradeState(state);
        return tx;
    }

    @Test
    void success_is_settled_and_closed_is_marked() {
        when(paymentService.findReconcileCandidates(50))
                .thenReturn(List.of(payment("P1"), payment("P2")));
        when(client.queryByOutTradeNo("P1")).thenReturn(tx("P1", "SUCCESS"));
        when(client.queryByOutTradeNo("P2")).thenReturn(tx("P2", "CLOSED"));

        job.reconcile();

        verify(settlement).settle(any());
        verify(paymentService).markClosed("P2", "CLOSED");
    }

    @Test
    void one_failure_does_not_stop_the_batch() {
        when(paymentService.findReconcileCandidates(50))
                .thenReturn(List.of(payment("P1"), payment("P2")));
        when(client.queryByOutTradeNo("P1")).thenThrow(new RuntimeException("boom"));
        when(client.queryByOutTradeNo("P2")).thenReturn(tx("P2", "SUCCESS"));

        job.reconcile();

        verify(settlement).settle(argThat(t -> "P2".equals(t.getOutTradeNo())));
    }

    @Test
    void republishes_success_with_unpublished_event() {
        when(paymentService.findReconcileCandidates(50)).thenReturn(List.of());
        when(paymentService.findUnpublishedSuccess(50))
                .thenReturn(List.of(payment("P3")));

        job.reconcile();

        verify(settlement).republishIfNeeded("P3");
    }

    @Test
    void republish_failure_does_not_stop_the_batch() {
        when(paymentService.findReconcileCandidates(50)).thenReturn(List.of());
        when(paymentService.findUnpublishedSuccess(50))
                .thenReturn(List.of(payment("P3"), payment("P4")));
        doThrow(new RuntimeException("kafka down"))
                .when(settlement).republishIfNeeded("P3");

        job.reconcile();

        verify(settlement).republishIfNeeded("P4");
    }
}
