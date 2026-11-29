package com.ticketcloud.payment.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.client.OrderClient;
import com.ticketcloud.payment.dto.OrderView;
import com.ticketcloud.payment.dto.PrepayResponse;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.ticketcloud.payment.wechat.WechatPayClient;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentServiceTest {

    private PaymentMapper paymentMapper;
    private OrderClient orderClient;
    private WechatPayClient wechatPayClient;
    private WechatPayProperties props;
    private PaymentService paymentService;

    @BeforeEach
    void setUp() {
        paymentMapper = mock(PaymentMapper.class);
        orderClient = mock(OrderClient.class);
        wechatPayClient = mock(WechatPayClient.class);
        props = new WechatPayProperties();
        props.setMode("mock");
        props.setAppId("wx-app");
        props.setMchId("1900000001");
        props.setNotifyUrl("http://localhost/notify");
        props.setPrepayReuseMinutes(120);
        paymentService = new PaymentService(paymentMapper, orderClient, wechatPayClient,
                props, new SimpleMeterRegistry());
    }

    private OrderView order(String status, Long userId) {
        OrderView o = new OrderView();
        o.setOrderNo("20261101120000ABCD");
        o.setUserId(userId);
        o.setTotalAmount(new BigDecimal("90.00"));
        o.setStatus(status);
        o.setExpireAt(LocalDateTime.now().plusMinutes(15));
        return o;
    }

    @Test
    void prepay_rejects_unknown_order() {
        when(orderClient.getOrder("X")).thenReturn(Result.error(ResultCode.NOT_FOUND, "订单不存在"));

        assertThrows(BusinessException.class, () -> paymentService.prepay(1L, "X"));
        verify(paymentMapper, never()).insert(any(Payment.class));
    }

    @Test
    void prepay_rejects_order_that_is_not_pending() {
        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PAID", 1L)));

        assertThrows(BusinessException.class,
                () -> paymentService.prepay(1L, "20261101120000ABCD"));
        verify(paymentMapper, never()).insert(any(Payment.class));
    }

    @Test
    void prepay_rejects_other_users_order() {
        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 2L)));

        assertThrows(BusinessException.class,
                () -> paymentService.prepay(1L, "20261101120000ABCD"));
    }

    @Test
    void prepay_rejects_expired_order() {
        OrderView order = order("PENDING_PAYMENT", 1L);
        order.setExpireAt(LocalDateTime.now().minusMinutes(1));
        when(orderClient.getOrder("20261101120000ABCD")).thenReturn(Result.success(order));

        assertThrows(BusinessException.class,
                () -> paymentService.prepay(1L, "20261101120000ABCD"));
    }

    @Test
    void prepay_creates_payment_and_returns_code_url() {
        String orderNo = "20261101120000ABCD";
        when(orderClient.getOrder(orderNo))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any())).thenReturn(null);
        var prepay = new com.ticketcloud.payment.dto.wechat.NativePrepayResponse();
        prepay.setCodeUrl("weixin://wxpay/bizpayurl?pr=abc");
        when(wechatPayClient.prepayNative(any())).thenReturn(prepay);

        PrepayResponse response = paymentService.prepay(1L, orderNo);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentMapper).insert(captor.capture());
        Payment inserted = captor.getValue();
        assertEquals(orderNo, inserted.getOrderNo());
        assertEquals("INIT", inserted.getStatus());
        assertEquals("WECHAT", inserted.getChannel());
        assertTrue(inserted.getPaymentNo().startsWith("PAY"));

        verify(paymentMapper).updateById(argThat((Payment p) ->
                "weixin://wxpay/bizpayurl?pr=abc".equals(p.getCodeUrl())));
        assertEquals("weixin://wxpay/bizpayurl?pr=abc", response.getCodeUrl());
        assertTrue(response.isMock());
    }

    @Test
    void prepay_reuses_existing_init_payment() {
        Payment existing = new Payment();
        existing.setPaymentNo("PAY-EXISTING");
        existing.setOrderNo("20261101120000ABCD");
        existing.setCodeUrl("weixin://existing");
        existing.setStatus("INIT");
        existing.setCreatedAt(LocalDateTime.now());

        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any())).thenReturn(existing);

        PrepayResponse response = paymentService.prepay(1L, "20261101120000ABCD");

        assertEquals("PAY-EXISTING", response.getPaymentNo());
        verify(paymentMapper, never()).insert(any(Payment.class));
        verify(wechatPayClient, never()).prepayNative(any());
    }

    @Test
    void prepay_completes_stale_init_without_code_url() {
        Payment stale = existing();
        stale.setCodeUrl(null);
        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any())).thenReturn(stale);
        var prepay = new com.ticketcloud.payment.dto.wechat.NativePrepayResponse();
        prepay.setCodeUrl("weixin://wxpay/bizpayurl?pr=recovered");
        when(wechatPayClient.prepayNative(any())).thenReturn(prepay);

        PrepayResponse response = paymentService.prepay(1L, "20261101120000ABCD");

        assertEquals("weixin://wxpay/bizpayurl?pr=recovered", response.getCodeUrl());
        verify(paymentMapper, never()).insert(any(Payment.class));
        verify(paymentMapper).updateById(argThat((Payment p) ->
                "weixin://wxpay/bizpayurl?pr=recovered".equals(p.getCodeUrl())));
    }

    @Test
    void prepay_returns_existing_payment_on_duplicate_key() {
        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any()))
                .thenReturn(null)
                .thenReturn(existing());
        when(paymentMapper.insert(any(Payment.class)))
                .thenThrow(new DuplicateKeyException("duplicate"));

        PrepayResponse response = paymentService.prepay(1L, "20261101120000ABCD");

        assertEquals("PAY-EXISTING", response.getPaymentNo());
        verify(wechatPayClient, never()).prepayNative(any());
    }

    private Payment existing() {
        Payment p = new Payment();
        p.setPaymentNo("PAY-EXISTING");
        p.setOrderNo("20261101120000ABCD");
        p.setAmount(new BigDecimal("90.00"));
        p.setCodeUrl("weixin://existing");
        p.setStatus("INIT");
        p.setCreatedAt(LocalDateTime.now());
        return p;
    }
}
