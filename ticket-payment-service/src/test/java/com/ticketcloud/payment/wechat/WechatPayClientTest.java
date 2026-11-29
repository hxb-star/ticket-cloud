package com.ticketcloud.payment.wechat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.NativePrepayRequest;
import com.ticketcloud.payment.dto.wechat.NativePrepayResponse;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.web.client.RestClient;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class WechatPayClientTest {

    private final WechatPayCrypto crypto = new WechatPayCrypto();
    private final WechatPaySigner signer = new WechatPaySigner(crypto);
    private final ObjectMapper objectMapper = new ObjectMapper();

    private record Setup(WechatPayProperties props,
                         WechatKeyManager keys,
                         KeyPair merchant,
                         KeyPair platform,
                         MockRestServiceServer server,
                         WechatPayClient client) {}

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

    private Setup setup() throws Exception {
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
        return new Setup(props, keys, merchant, platform, server, client);
    }

    private HttpHeaders signedResponseHeaders(String body, KeyPair platform) {
        HttpHeaders headers = new HttpHeaders();
        signer.signResponseHeaders(headers, body, "P-SERIAL", platform.getPrivate());
        return headers;
    }

    /**
     * 解析实际发出的 Authorization 头，并用商户公钥按给定 method/path/body 验证签名。
     * 这样签名覆盖 mock 前缀、query 与请求体的行为才真正被测试到。
     */
    private RequestMatcher signedRequest(String method, String path, String expectedBody,
                                         KeyPair merchant) {
        return request -> {
            String authorization = request.getHeaders().getFirst("Authorization");
            assertNotNull(authorization, "请求缺少 Authorization 头");
            signer.verifyRequest(authorization, method, path, expectedBody,
                    "1900000001", merchant.getPublic());
        };
    }

    @Test
    void prepay_sends_signed_request_and_verifies_response() throws Exception {
        Setup s = setup();

        NativePrepayRequest request = new NativePrepayRequest(
                "wx-app", "1900000001", "电影票", "PAY1",
                "2026-11-29T12:15:00+08:00", "http://localhost/notify", 9000, "O1");
        String expectedBody = objectMapper.writeValueAsString(request);
        String responseBody = "{\"code_url\":\"weixin://wxpay/bizpayurl?pr=abc\"}";

        s.server().expect(requestTo("http://mock.local/mock/wechatpay/v3/pay/transactions/native"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", org.hamcrest.Matchers.startsWith("WECHATPAY2-SHA256-RSA2048")))
                .andExpect(signedRequest("POST", "/mock/wechatpay/v3/pay/transactions/native",
                        expectedBody, s.merchant()))
                .andExpect(content().json(expectedBody))
                .andRespond(withSuccess(responseBody, MediaType.APPLICATION_JSON)
                        .headers(signedResponseHeaders(responseBody, s.platform())));

        NativePrepayResponse response = s.client().prepayNative(request);

        assertEquals("weixin://wxpay/bizpayurl?pr=abc", response.getCodeUrl());
        s.server().verify();
    }

    @Test
    void tampered_response_signature_is_rejected() throws Exception {
        Setup s = setup();

        NativePrepayRequest request = new NativePrepayRequest(
                "wx-app", "1900000001", "电影票", "PAY1",
                "2026-11-29T12:15:00+08:00", "http://localhost/notify", 9000, "O1");
        String responseBody = "{\"code_url\":\"weixin://x\"}";

        s.server().expect(requestTo("http://mock.local/mock/wechatpay/v3/pay/transactions/native"))
                .andRespond(withSuccess(responseBody + "tampered", MediaType.APPLICATION_JSON)
                        .headers(signedResponseHeaders(responseBody, s.platform())));

        WechatPayException exception = assertThrows(WechatPayException.class,
                () -> s.client().prepayNative(request));

        assertEquals("SIGN_ERROR", exception.getCode());
        s.server().verify();
    }

    @Test
    void query_by_out_trade_no_signs_path_with_query_and_verifies_response() throws Exception {
        Setup s = setup();

        String signPath = "/mock/wechatpay/v3/pay/transactions/out-trade-no/PAY1?mchid=1900000001";
        String responseBody = "{\"out_trade_no\":\"PAY1\",\"trade_state\":\"SUCCESS\","
                + "\"amount\":{\"total\":9000,\"currency\":\"CNY\"}}";

        s.server().expect(requestTo("http://mock.local" + signPath))
                .andExpect(method(HttpMethod.GET))
                .andExpect(signedRequest("GET", signPath, "", s.merchant()))
                .andRespond(withSuccess(responseBody, MediaType.APPLICATION_JSON)
                        .headers(signedResponseHeaders(responseBody, s.platform())));

        WechatTransaction transaction = s.client().queryByOutTradeNo("PAY1");

        assertEquals("SUCCESS", transaction.getTradeState());
        assertEquals(9000, transaction.getAmount().getTotal());
        s.server().verify();
    }

    @Test
    void close_sends_signed_body_and_accepts_empty_204_response() throws Exception {
        Setup s = setup();

        String signPath = "/mock/wechatpay/v3/pay/transactions/out-trade-no/PAY1/close";
        String expectedBody = objectMapper.writeValueAsString(Map.of("mchid", "1900000001"));

        s.server().expect(requestTo("http://mock.local" + signPath))
                .andExpect(method(HttpMethod.POST))
                .andExpect(signedRequest("POST", signPath, expectedBody, s.merchant()))
                .andExpect(content().json(expectedBody))
                .andRespond(withStatus(HttpStatus.NO_CONTENT)
                        .headers(signedResponseHeaders("", s.platform())));

        s.client().close("PAY1");

        s.server().verify();
    }
}
