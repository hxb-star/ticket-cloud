package com.ticketcloud.payment.wechat.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.math.BigDecimal;
import java.security.KeyPair;
import java.security.KeyPairGenerator;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MockWechatPayControllerTest {

    private final WechatPayCrypto crypto = new WechatPayCrypto();
    private final WechatPaySigner signer = new WechatPaySigner(crypto);
    private final ObjectMapper objectMapper = new ObjectMapper();

    private WechatPayProperties props;
    private WechatKeyManager keys;
    private PaymentService paymentService;
    private MockWechatPayController controller;
    private KeyPair merchant;
    private KeyPair platform;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        merchant = generator.generateKeyPair();
        platform = generator.generateKeyPair();

        props = new WechatPayProperties();
        props.setMode("mock");
        props.setAppId("wx-app");
        props.setMchId("1900000001");
        props.setApiV3Key("0123456789abcdef0123456789abcdef");

        keys = mock(WechatKeyManager.class);
        when(keys.merchantPublicKey()).thenReturn(merchant.getPublic());
        when(keys.platformPrivateKey()).thenReturn(platform.getPrivate());
        when(keys.platformSerial()).thenReturn("P-SERIAL");

        paymentService = mock(PaymentService.class);
        controller = new MockWechatPayController(props, signer, keys, objectMapper, paymentService);
    }

    private Payment payment(String status) {
        Payment p = new Payment();
        p.setPaymentNo("PAY1");
        p.setAmount(new BigDecimal("90.00"));
        p.setStatus(status);
        return p;
    }

    private MockHttpServletRequest request(String method, String uri, String body) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRemoteAddr("127.0.0.1");
        request.setContentType("application/json");
        request.setContent(body.getBytes());
        request.addHeader("Authorization", signer.authorization(
                method, uri, body, "1900000001", "M-SERIAL", merchant.getPrivate()));
        return request;
    }

    @Test
    void native_prepay_returns_code_url() throws Exception {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("INIT"));
        String body = "{\"out_trade_no\":\"PAY1\",\"amount\":{\"total\":9000,\"currency\":\"CNY\"}}";
        MockHttpServletRequest request = request("POST", "/mock/wechatpay/v3/pay/transactions/native", body);

        ResponseEntity<String> response = controller.nativePrepay(request, body);

        assertEquals(200, response.getStatusCode().value());
        assertTrue(response.getBody().contains("weixin://wxpay/bizpayurl?pr=MOCKPAY1"));
    }

    @Test
    void query_maps_init_to_notpay() throws Exception {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("INIT"));
        String uri = "/mock/wechatpay/v3/pay/transactions/out-trade-no/PAY1";
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setRemoteAddr("127.0.0.1");
        request.setQueryString("mchid=1900000001");
        request.addHeader("Authorization", signer.authorization(
                "GET", uri + "?mchid=1900000001", "", "1900000001", "M-SERIAL", merchant.getPrivate()));

        ResponseEntity<String> response = controller.query(request, "PAY1", "1900000001");

        assertEquals(200, response.getStatusCode().value());
        assertTrue(response.getBody().contains("\"trade_state\":\"NOTPAY\""));
    }

    @Test
    void close_on_paid_order_returns_orderpaid() {
        when(paymentService.findByPaymentNo("PAY1")).thenReturn(payment("SUCCESS"));
        String uri = "/mock/wechatpay/v3/pay/transactions/out-trade-no/PAY1/close";
        String body = "{\"mchid\":\"1900000001\"}";
        MockHttpServletRequest request = request("POST", uri, body);

        ResponseEntity<String> response = controller.close(request, "PAY1", body);

        assertEquals(400, response.getStatusCode().value());
        assertTrue(response.getBody().contains("ORDERPAID"));
        verify(paymentService, never()).markClosed(anyString(), anyString());
    }
}
