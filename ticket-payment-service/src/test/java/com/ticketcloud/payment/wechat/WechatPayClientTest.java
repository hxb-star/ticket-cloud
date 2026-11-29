package com.ticketcloud.payment.wechat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.NativePrepayRequest;
import com.ticketcloud.payment.dto.wechat.NativePrepayResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.security.KeyPair;
import java.security.KeyPairGenerator;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class WechatPayClientTest {

    private final WechatPayCrypto crypto = new WechatPayCrypto();
    private final WechatPaySigner signer = new WechatPaySigner(crypto);
    private final ObjectMapper objectMapper = new ObjectMapper();

    private KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private WechatPayProperties props() {
        WechatPayProperties props = new WechatPayProperties();
        props.setMode("mock");
        props.setBaseUrl("http://mock.local/mock/wechatpay");
        props.setMchId("1900000001");
        props.setPlatformSerialNumber("P-SERIAL");
        props.setApiV3Key("0123456789abcdef0123456789abcdef");
        return props;
    }

    @Test
    void prepay_sends_signed_request_and_verifies_response() throws Exception {
        KeyPair merchant = keyPair();
        KeyPair platform = keyPair();
        WechatPayProperties props = props();

        WechatKeyManager keys = mock(WechatKeyManager.class);
        when(keys.merchantPrivateKey()).thenReturn(merchant.getPrivate());
        when(keys.merchantSerial()).thenReturn("M-SERIAL");
        when(keys.platformPublicKey()).thenReturn(platform.getPublic());
        when(keys.platformSerial()).thenReturn("P-SERIAL");

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WechatPayHttpClient http = new WechatPayHttpClient(builder, props, signer, keys, objectMapper);
        WechatPayClient client = new WechatPayClient(http, props, objectMapper);

        String responseBody = "{\"code_url\":\"weixin://wxpay/bizpayurl?pr=abc\"}";
        HttpHeaders headers = new HttpHeaders();
        signer.signResponseHeaders(headers, responseBody, "P-SERIAL", platform.getPrivate());

        server.expect(requestTo("http://mock.local/mock/wechatpay/v3/pay/transactions/native"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", org.hamcrest.Matchers.startsWith("WECHATPAY2-SHA256-RSA2048")))
                .andExpect(jsonPath("$.out_trade_no").value("PAY1"))
                .andExpect(jsonPath("$.amount.total").value(9000))
                .andRespond(withSuccess(responseBody, MediaType.APPLICATION_JSON).headers(headers));

        NativePrepayResponse response = client.prepayNative(new NativePrepayRequest(
                "wx-app", "1900000001", "电影票", "PAY1",
                "2026-11-29T12:15:00+08:00", "http://localhost/notify", 9000, "O1"));

        assertEquals("weixin://wxpay/bizpayurl?pr=abc", response.getCodeUrl());
        server.verify();
    }

    @Test
    void tampered_response_signature_is_rejected() throws Exception {
        KeyPair merchant = keyPair();
        KeyPair platform = keyPair();
        WechatPayProperties props = props();

        WechatKeyManager keys = mock(WechatKeyManager.class);
        when(keys.merchantPrivateKey()).thenReturn(merchant.getPrivate());
        when(keys.merchantSerial()).thenReturn("M-SERIAL");
        when(keys.platformPublicKey()).thenReturn(platform.getPublic());
        when(keys.platformSerial()).thenReturn("P-SERIAL");

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WechatPayHttpClient http = new WechatPayHttpClient(builder, props, signer, keys, objectMapper);
        WechatPayClient client = new WechatPayClient(http, props, objectMapper);

        String responseBody = "{\"code_url\":\"weixin://x\"}";
        HttpHeaders headers = new HttpHeaders();
        signer.signResponseHeaders(headers, responseBody, "P-SERIAL", platform.getPrivate());

        server.expect(requestTo("http://mock.local/mock/wechatpay/v3/pay/transactions/native"))
                .andRespond(withSuccess(responseBody + "tampered", MediaType.APPLICATION_JSON).headers(headers));

        assertThrows(WechatPayException.class, () -> client.prepayNative(new NativePrepayRequest(
                "wx-app", "1900000001", "电影票", "PAY1",
                "2026-11-29T12:15:00+08:00", "http://localhost/notify", 9000, "O1")));
    }
}
