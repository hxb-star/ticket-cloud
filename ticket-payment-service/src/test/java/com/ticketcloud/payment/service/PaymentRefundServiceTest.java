package com.ticketcloud.payment.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.dto.wechat.RefundRequest;
import com.ticketcloud.payment.dto.wechat.RefundResponse;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.ticketcloud.payment.wechat.WechatPayClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentRefundServiceTest {

    private PaymentService paymentService;
    private PaymentMapper paymentMapper;
    private WechatPayClient client;
    private PaymentRefundService service;

    @BeforeEach
    void setUp() {
        paymentService = mock(PaymentService.class);
        paymentMapper = mock(PaymentMapper.class);
        client = mock(WechatPayClient.class);
        service = new PaymentRefundService(paymentService, paymentMapper, client,
                new SimpleMeterRegistry());
    }

    private Payment payment(String status, String refundStatus) {
        Payment p = new Payment();
        p.setPaymentNo("PAY1");
        p.setOrderNo("O-1");
        p.setAmount(new BigDecimal("90.00"));
        p.setStatus(status);
        p.setRefundStatus(refundStatus);
        return p;
    }

    private RefundResponse response(String status, String refundId) {
        RefundResponse r = new RefundResponse();
        r.setStatus(status);
        r.setRefundId(refundId);
        return r;
    }

    @Test
    void refund_success_marks_payment_refunded() {
        when(paymentService.findByPaymentNo("PAY1"))
                .thenReturn(payment("SUCCESS", "NONE"));
        when(paymentMapper.update(any(), any())).thenReturn(1);
        when(client.refund(any())).thenReturn(response("SUCCESS", "RF-1"));

        service.refund("PAY1", "订单已取消");

        ArgumentCaptor<RefundRequest> req = ArgumentCaptor.forClass(RefundRequest.class);
        verify(client).refund(req.capture());
        assertEquals("PAY1", req.getValue().getOutTradeNo());
        assertEquals("RFPAY1", req.getValue().getOutRefundNo());
        assertEquals(9000, req.getValue().getAmount().getTotal());
        verify(paymentService).markRefundSucceeded(
                eq("PAY1"), eq("RF-1"), any(BigDecimal.class), any(LocalDateTime.class));
    }

    @Test
    void already_refunded_is_noop() {
        when(paymentService.findByPaymentNo("PAY1"))
                .thenReturn(payment("SUCCESS", "SUCCESS"));

        service.refund("PAY1", "重复请求");

        verifyNoInteractions(client);
        verify(paymentMapper, never()).update(any(), any());
    }

    @Test
    void unpaid_payment_cannot_be_refunded() {
        when(paymentService.findByPaymentNo("PAY1"))
                .thenReturn(payment("INIT", "NONE"));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.refund("PAY1", "测试"));

        assertEquals(ResultCode.BAD_REQUEST, e.getResultCode());
        verifyNoInteractions(client);
    }

    @Test
    void refunding_is_treated_as_already_accepted() {
        when(paymentService.findByPaymentNo("PAY1"))
                .thenReturn(payment("SUCCESS", "REFUNDING"));

        service.refund("PAY1", "重复请求");

        verifyNoInteractions(client);
        verify(paymentMapper, never()).update(any(), any());
    }

    @Test
    void lost_race_to_another_thread_is_noop() {
        when(paymentService.findByPaymentNo("PAY1"))
                .thenReturn(payment("SUCCESS", "NONE"))
                .thenReturn(payment("SUCCESS", "REFUNDING"));
        when(paymentMapper.update(any(), any())).thenReturn(0);

        service.refund("PAY1", "并发");

        verifyNoInteractions(client);
    }

    @Test
    void wechat_failure_marks_failed_and_propagates() {
        when(paymentService.findByPaymentNo("PAY1"))
                .thenReturn(payment("SUCCESS", "NONE"));
        when(paymentMapper.update(any(), any())).thenReturn(1);
        when(client.refund(any())).thenThrow(new RuntimeException("network"));

        assertThrows(RuntimeException.class, () -> service.refund("PAY1", "测试"));

        verify(paymentService).markRefundFailed("PAY1");
    }

    @Test
    void processing_keeps_refunding_until_query_finishes() {
        when(paymentService.findByPaymentNo("PAY1"))
                .thenReturn(payment("SUCCESS", "NONE"));
        when(paymentMapper.update(any(), any())).thenReturn(1);
        when(client.refund(any())).thenReturn(response("PROCESSING", "RF-1"));

        service.refund("PAY1", "测试");

        verify(paymentService, never()).markRefundSucceeded(any(), any(), any(), any());
        verify(paymentService, never()).markRefundFailed(any());
    }

    @Test
    void reconcile_marks_successful_refund() {
        when(paymentService.findRefunding(50))
                .thenReturn(List.of(payment("SUCCESS", "REFUNDING")));
        when(client.queryRefund("RFPAY1")).thenReturn(response("SUCCESS", "RF-1"));

        service.reconcileRefunding(50);

        verify(paymentService).markRefundSucceeded(
                eq("PAY1"), eq("RF-1"), any(BigDecimal.class), any(LocalDateTime.class));
    }

    @Test
    void reconcile_marks_terminal_failure() {
        when(paymentService.findRefunding(50))
                .thenReturn(List.of(payment("SUCCESS", "REFUNDING")));
        when(client.queryRefund("RFPAY1")).thenReturn(response("ABNORMAL", "RF-1"));

        service.reconcileRefunding(50);

        verify(paymentService).markRefundFailed("PAY1");
    }
}
