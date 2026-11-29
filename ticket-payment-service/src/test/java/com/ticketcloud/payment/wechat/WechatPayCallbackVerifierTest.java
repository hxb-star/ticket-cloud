package com.ticketcloud.payment.wechat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.WechatNotifyRequest;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WechatPayCallbackVerifierTest {

    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";

    private final WechatPayCrypto crypto = new WechatPayCrypto();
    private final WechatPaySigner signer = new WechatPaySigner(crypto);
    private final ObjectMapper objectMapper = new ObjectMapper();

    private WechatKeyManager keys;
    private KeyPair platform;
    private WechatPayCallbackVerifier verifier;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        platform = generator.generateKeyPair();

        WechatPayProperties props = new WechatPayProperties();
        props.setMode("mock");
        props.setApiV3Key(API_V3_KEY);
        props.setAppId("wx-app");
        props.setMchId("1900000001");
        props.setPlatformSerialNumber("P-SERIAL");

        keys = mock(WechatKeyManager.class);
        when(keys.platformPublicKey()).thenReturn(platform.getPublic());
        when(keys.platformPrivateKey()).thenReturn(platform.getPrivate());
        when(keys.platformSerial()).thenReturn("P-SERIAL");

        verifier = new WechatPayCallbackVerifier(props, crypto, signer, keys, objectMapper);
    }

    private String signedBody(String plainTransaction) throws Exception {
        String nonce = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String cipher = crypto.encrypt(plainTransaction, API_V3_KEY, "transaction", nonce);
        WechatNotifyRequest request = new WechatNotifyRequest();
        request.setId("EV1");
        request.setEventType("TRANSACTION.SUCCESS");
        request.setResourceType("encrypt-resource");
        request.setResource(new WechatNotifyRequest.Resource(
                "transaction", "AEAD_AES_256_GCM", cipher, "transaction", nonce));
        return objectMapper.writeValueAsString(request);
    }

    private String[] signedHeaders(String body) {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String signature = crypto.sign(timestamp + "\n" + nonce + "\n" + body + "\n", platform.getPrivate());
        return new String[]{signature, timestamp, nonce};
    }

    @Test
    void verifies_and_decrypts_transaction() throws Exception {
        String plain = "{\"appid\":\"wx-app\",\"mchid\":\"1900000001\","
                + "\"out_trade_no\":\"PAY1\",\"trade_state\":\"SUCCESS\","
                + "\"transaction_id\":\"TX1\",\"amount\":{\"total\":9000,\"currency\":\"CNY\"}}";
        String body = signedBody(plain);
        String[] headers = signedHeaders(body);

        WechatTransaction tx = verifier.verify(body, headers[0], headers[1], headers[2], "P-SERIAL");

        assertNotNull(tx);
        assertEquals("PAY1", tx.getOutTradeNo());
        assertEquals("SUCCESS", tx.getTradeState());
        assertEquals(9000, tx.getAmount().getTotal());
    }

    @Test
    void tampered_body_is_rejected() throws Exception {
        String body = signedBody("{}");
        String[] headers = signedHeaders(body);

        WechatPayException e = assertThrows(WechatPayException.class,
                () -> verifier.verify(body + " ", headers[0], headers[1], headers[2], "P-SERIAL"));
        assertEquals(401, e.getHttpStatus());
    }

    @Test
    void old_timestamp_is_rejected() throws Exception {
        String body = signedBody("{}");
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000 - 600);
        String nonce = "abcdefghijkl";
        String signature = crypto.sign(timestamp + "\n" + nonce + "\n" + body + "\n", platform.getPrivate());

        assertThrows(WechatPayException.class,
                () -> verifier.verify(body, signature, timestamp, nonce, "P-SERIAL"));
    }
}
