package com.ticketcloud.payment.wechat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class WechatPaySignerTest {

    private final WechatPayCrypto crypto = new WechatPayCrypto();
    private final WechatPaySigner signer = new WechatPaySigner(crypto);

    private KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    @Test
    void request_authorization_can_be_verified() throws Exception {
        KeyPair kp = keyPair();
        String authorization = signer.authorization(
                "POST", "/v3/pay/transactions/native", "{\"a\":1}",
                "1900000001", "M-SERIAL", kp.getPrivate());

        assertDoesNotThrow(() -> signer.verifyRequest(
                authorization, "POST", "/v3/pay/transactions/native", "{\"a\":1}",
                "1900000001", kp.getPublic()));
    }

    @Test
    void tampered_body_fails_request_verification() throws Exception {
        KeyPair kp = keyPair();
        String authorization = signer.authorization(
                "POST", "/v3/pay/transactions/native", "{\"a\":1}",
                "1900000001", "M-SERIAL", kp.getPrivate());

        WechatPayException e = assertThrows(WechatPayException.class, () -> signer.verifyRequest(
                authorization, "POST", "/v3/pay/transactions/native", "{\"a\":2}",
                "1900000001", kp.getPublic()));
        assertEquals(401, e.getHttpStatus());
    }

    @Test
    void response_headers_can_be_verified() throws Exception {
        KeyPair kp = keyPair();
        String body = "{\"code_url\":\"weixin://x\"}";
        HttpHeaders headers = new HttpHeaders();
        signer.signResponseHeaders(headers, body, "P-SERIAL", kp.getPrivate());

        assertDoesNotThrow(() -> signer.verifyResponse(headers, body, kp.getPublic(), "P-SERIAL"));
    }

    @Test
    void old_timestamp_is_rejected() throws Exception {
        KeyPair kp = keyPair();
        String body = "{}";
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000 - 600);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String signature = crypto.sign(timestamp + "\n" + nonce + "\n" + body + "\n", kp.getPrivate());
        HttpHeaders headers = new HttpHeaders();
        headers.set("Wechatpay-Timestamp", timestamp);
        headers.set("Wechatpay-Nonce", nonce);
        headers.set("Wechatpay-Signature", signature);
        headers.set("Wechatpay-Serial", "P-SERIAL");

        assertThrows(WechatPayException.class,
                () -> signer.verifyResponse(headers, body, kp.getPublic(), "P-SERIAL"));
    }
}
