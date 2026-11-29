package com.ticketcloud.payment.wechat.mock;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MockPayServiceTest {

    private PaymentService paymentService;
    private MockWechatPayNotifier notifier;
    private MockPayService service;

    @BeforeEach
    void setUp() {
        paymentService = mock(PaymentService.class);
        notifier = mock(MockWechatPayNotifier.class);
        WechatPayProperties props = new WechatPayProperties();
        props.setAppId("wx-app");
        props.setMchId("1900000001");
        service = new MockPayService(paymentService, notifier, props);
    }

    private Payment payment(String status, Long userId) {
        Payment p = new Payment();
        p.setPaymentNo("PAY1");
        p.setOrderNo("O1");
        p.setUserId(userId);
        p.setAmount(new BigDecimal("90.00"));
        p.setStatus(status);
        return p;
    }

    @Test
    void simulate_builds_success_transaction_and_notifies() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("INIT", 1L));

        service.simulate(1L, "PAY1");

        ArgumentCaptor<WechatTransaction> captor = ArgumentCaptor.forClass(WechatTransaction.class);
        verify(notifier).notify(captor.capture());
        WechatTransaction tx = captor.getValue();
        assertEquals("PAY1", tx.getOutTradeNo());
        assertEquals("SUCCESS", tx.getTradeState());
        assertEquals(9000, tx.getAmount().getTotal());
        assertEquals("wx-app", tx.getAppid());
    }

    @Test
    void rejects_other_users_payment() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("INIT", 2L));

        assertThrows(BusinessException.class, () -> service.simulate(1L, "PAY1"));
        verify(notifier, never()).notify(any());
    }

    @Test
    void rejects_non_init_payment() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("SUCCESS", 1L));

        assertThrows(BusinessException.class, () -> service.simulate(1L, "PAY1"));
    }
}
