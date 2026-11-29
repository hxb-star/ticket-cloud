package com.ticketcloud.payment.wechat;

import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;

import static org.junit.jupiter.api.Assertions.*;

class WechatPayCryptoTest {

    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";
    private static final String NONCE = "123456789012";
    private final WechatPayCrypto crypto = new WechatPayCrypto();

    private KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    @Test
    void sign_and_verify_round_trip() throws Exception {
        KeyPair kp = keyPair();
        String message = "POST\n/v3/pay/transactions/native\n1700000000\nabc\n{}\n";
        String signature = crypto.sign(message, kp.getPrivate());

        assertTrue(crypto.verify(message, signature, kp.getPublic()));
        assertFalse(crypto.verify(message + "x", signature, kp.getPublic()));
    }

    @Test
    void aes_gcm_round_trip() {
        String plain = "{\"out_trade_no\":\"PAY1\"}";
        String cipher = crypto.encrypt(plain, API_V3_KEY, "transaction", NONCE);

        assertEquals(plain, crypto.decrypt(cipher, API_V3_KEY, "transaction", NONCE));
    }

    @Test
    void wrong_api_v3_key_fails() {
        String cipher = crypto.encrypt("hello", API_V3_KEY, "transaction", NONCE);

        assertThrows(WechatPayException.class,
                () -> crypto.decrypt(cipher, "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx", "transaction", NONCE));
    }

    @Test
    void derives_public_key_from_private_key() throws Exception {
        KeyPair kp = keyPair();
        var derived = crypto.derivePublicKey(kp.getPrivate());

        assertEquals(kp.getPublic(), derived);
    }
}
