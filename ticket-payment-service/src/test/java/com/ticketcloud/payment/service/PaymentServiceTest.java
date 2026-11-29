package com.ticketcloud.payment.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.client.OrderClient;
import com.ticketcloud.payment.dto.OrderView;
import com.ticketcloud.payment.dto.PrepayResponse;
import com.ticketcloud.payment.dto.wechat.NativePrepayRequest;
import com.ticketcloud.payment.dto.wechat.NativePrepayResponse;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.ticketcloud.payment.wechat.WechatPayClient;
import com.ticketcloud.payment.wechat.WechatPayException;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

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
        when(paymentMapper.update(any(), any())).thenReturn(1);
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

    private NativePrepayResponse prepayResponse(String codeUrl) {
        NativePrepayResponse resp = new NativePrepayResponse();
        resp.setCodeUrl(codeUrl);
        return resp;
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
        OrderView order = order("PENDING_PAYMENT", 1L);
        when(orderClient.getOrder(orderNo)).thenReturn(Result.success(order));
        when(paymentMapper.selectOne(any())).thenReturn(null);
        when(wechatPayClient.prepayNative(any()))
                .thenReturn(prepayResponse("weixin://wxpay/bizpayurl?pr=abc"));

        PrepayResponse response = paymentService.prepay(1L, orderNo);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentMapper).insert(captor.capture());
        Payment inserted = captor.getValue();
        assertEquals(orderNo, inserted.getOrderNo());
        assertEquals("INIT", inserted.getStatus());
        assertEquals("WECHAT", inserted.getChannel());
        assertTrue(inserted.getPaymentNo().startsWith("PAY"));

        verify(paymentMapper).update(argThat((Payment p) ->
                "weixin://wxpay/bizpayurl?pr=abc".equals(p.getCodeUrl())), any());
        verify(paymentMapper, never()).updateById(any(Payment.class));
        assertEquals("weixin://wxpay/bizpayurl?pr=abc", response.getCodeUrl());
        assertTrue(response.isMock());
        assertEquals(order.getExpireAt(), response.getExpiresAt());
    }

    @Test
    void prepay_success_update_is_conditional() {
        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any())).thenReturn(null);
        when(wechatPayClient.prepayNative(any())).thenReturn(prepayResponse("weixin://x"));

        paymentService.prepay(1L, "20261101120000ABCD");

        verify(paymentMapper).update(any(Payment.class), any());
        verify(paymentMapper, never()).updateById(any(Payment.class));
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
        when(wechatPayClient.prepayNative(any()))
                .thenReturn(prepayResponse("weixin://wxpay/bizpayurl?pr=recovered"));

        PrepayResponse response = paymentService.prepay(1L, "20261101120000ABCD");

        assertEquals("weixin://wxpay/bizpayurl?pr=recovered", response.getCodeUrl());
        verify(paymentMapper, never()).insert(any(Payment.class));
        verify(paymentMapper).update(argThat((Payment p) ->
                "weixin://wxpay/bizpayurl?pr=recovered".equals(p.getCodeUrl())), any());
        verify(paymentMapper, never()).updateById(any(Payment.class));
    }

    @Test
    void prepay_rejects_fresh_init_without_code_url() {
        Payment fresh = existing();
        fresh.setCodeUrl(null);
        fresh.setCreatedAt(LocalDateTime.now());
        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any())).thenReturn(fresh);

        assertThrows(BusinessException.class,
                () -> paymentService.prepay(1L, "20261101120000ABCD"));
        verify(paymentMapper, never()).insert(any(Payment.class));
        verify(wechatPayClient, never()).prepayNative(any());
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

    @Test
    void prepay_marks_failed_when_wechat_fails() {
        when(orderClient.getOrder("20261101120000ABCD"))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any())).thenReturn(null);
        when(wechatPayClient.prepayNative(any()))
                .thenThrow(new WechatPayException(500, "SYSTEM_ERROR", "boom"));

        BusinessException e = assertThrows(BusinessException.class,
                () -> paymentService.prepay(1L, "20261101120000ABCD"));

        assertTrue(e.getMessage().contains("下单失败"));
        verify(paymentMapper).update(any(Payment.class), any());
        verify(paymentMapper, never()).updateById(any(Payment.class));
    }

    @Test
    void prepay_does_not_overwrite_success_on_update_conflict() {
        String orderNo = "20261101120000ABCD";
        Payment success = existing();
        success.setStatus("SUCCESS");
        success.setCodeUrl("weixin://paid");
        when(orderClient.getOrder(orderNo))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any()))
                .thenReturn(null)
                .thenReturn(success);
        when(wechatPayClient.prepayNative(any())).thenReturn(prepayResponse("weixin://new"));
        when(paymentMapper.update(any(), any())).thenReturn(0);

        BusinessException e = assertThrows(BusinessException.class,
                () -> paymentService.prepay(1L, orderNo));

        assertTrue(e.getMessage().contains("订单已支付"));
    }

    @Test
    void prepay_passes_expected_request_to_wechat() {
        String orderNo = "20261101120000ABCD";
        when(orderClient.getOrder(orderNo))
                .thenReturn(Result.success(order("PENDING_PAYMENT", 1L)));
        when(paymentMapper.selectOne(any())).thenReturn(null);
        when(wechatPayClient.prepayNative(any())).thenReturn(prepayResponse("weixin://x"));

        paymentService.prepay(1L, orderNo);

        ArgumentCaptor<Payment> paymentCaptor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentMapper).insert(paymentCaptor.capture());
        ArgumentCaptor<NativePrepayRequest> requestCaptor =
                ArgumentCaptor.forClass(NativePrepayRequest.class);
        verify(wechatPayClient).prepayNative(requestCaptor.capture());

        NativePrepayRequest request = requestCaptor.getValue();
        assertEquals("wx-app", request.getAppid());
        assertEquals("1900000001", request.getMchid());
        assertEquals(paymentCaptor.getValue().getPaymentNo(), request.getOutTradeNo());
        assertEquals(9000, request.getAmount().getTotal());
        assertEquals(orderNo, request.getAttach());
        assertEquals("http://localhost/notify", request.getNotifyUrl());
        assertTrue(request.getTimeExpire().endsWith("+08:00"));
    }

    @Test
    void findUnpublishedSuccess_returns_mapper_rows() {
        List<Payment> rows = List.of(new Payment(), new Payment());
        when(paymentMapper.selectList(any())).thenReturn(rows);

        List<Payment> result = paymentService.findUnpublishedSuccess(50);

        assertEquals(rows, result);
        verify(paymentMapper).selectList(any());
    }

    private Payment existing() {
        Payment p = new Payment();
        p.setPaymentNo("PAY-EXISTING");
        p.setOrderNo("20261101120000ABCD");
        p.setAmount(new BigDecimal("90.00"));
        p.setCodeUrl("weixin://existing");
        p.setStatus("INIT");
        p.setCreatedAt(LocalDateTime.now().minusMinutes(1));
        return p;
    }
}
