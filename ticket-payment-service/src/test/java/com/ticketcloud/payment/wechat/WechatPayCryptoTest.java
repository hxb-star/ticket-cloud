package com.ticketcloud.payment.wechat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class WechatPayCryptoTest {

    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";
    private static final String NONCE = "123456789012";
    private final WechatPayCrypto crypto = new WechatPayCrypto();

    @TempDir
    Path tempDir;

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
    void aes_aad_mismatch_fails() {
        String cipher = crypto.encrypt("hello", API_V3_KEY, "transaction", NONCE);

        assertThrows(WechatPayException.class,
                () -> crypto.decrypt(cipher, API_V3_KEY, "wrong-aad", NONCE));
    }

    @Test
    void aes_wrong_nonce_fails() {
        String cipher = crypto.encrypt("hello", API_V3_KEY, "transaction", NONCE);

        assertThrows(WechatPayException.class,
                () -> crypto.decrypt(cipher, API_V3_KEY, "transaction", "012345678901"));
    }

    @Test
    void aes_tampered_tag_fails() {
        String cipher = crypto.encrypt("hello", API_V3_KEY, "transaction", NONCE);
        byte[] bytes = Base64.getDecoder().decode(cipher);
        bytes[bytes.length - 1] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(bytes);

        assertThrows(WechatPayException.class,
                () -> crypto.decrypt(tampered, API_V3_KEY, "transaction", NONCE));
    }

    @Test
    void invalid_base64_signature_returns_false() throws Exception {
        KeyPair kp = keyPair();

        assertFalse(crypto.verify("msg", "not-base64!!", kp.getPublic()));
    }

    @Test
    void non_32_byte_key_rejected() {
        assertThrows(WechatPayException.class,
                () -> crypto.encrypt("hello", "short-key", "transaction", NONCE));
    }

    @Test
    void non_12_byte_nonce_rejected_on_encrypt() {
        assertThrows(WechatPayException.class,
                () -> crypto.encrypt("hello", API_V3_KEY, "transaction", "short"));
    }

    @Test
    void non_12_byte_nonce_rejected_on_decrypt() {
        assertThrows(WechatPayException.class,
                () -> crypto.decrypt("abc", API_V3_KEY, "transaction", "short"));
    }

    @Test
    void derives_public_key_from_private_key() throws Exception {
        KeyPair kp = keyPair();
        var derived = crypto.derivePublicKey(kp.getPrivate());

        assertEquals(kp.getPublic(), derived);
    }

    @Test
    void write_creates_parent_dirs_and_rejects_existing_file() throws Exception {
        Path pem = tempDir.resolve("nested/keys/apiclient_key.pem");
        PrivateKey key = crypto.generateKeyPair().getPrivate();

        crypto.writePrivateKey(pem, key);
        assertTrue(Files.exists(pem));

        WechatPayException ex = assertThrows(WechatPayException.class,
                () -> crypto.writePrivateKey(pem, key));
        assertTrue(ex.getMessage().contains("文件已存在"));
    }
}
