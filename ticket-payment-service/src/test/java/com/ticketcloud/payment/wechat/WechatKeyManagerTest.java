package com.ticketcloud.payment.wechat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WechatKeyManagerTest {

    @TempDir
    Path tempDir;

    private WechatPayProperties mockProps() {
        WechatPayProperties props = new WechatPayProperties();
        props.setMode("mock");
        props.setKeyDir(tempDir.toString());
        props.setMerchantSerialNumber("M-SERIAL");
        props.setPlatformSerialNumber("P-SERIAL");
        props.setApiV3Key("0123456789abcdef0123456789abcdef");
        return props;
    }

    @Test
    void mock_mode_generates_keys_and_reloads_them() {
        WechatKeyManager first = new WechatKeyManager(mockProps(), new WechatPayCrypto());
        first.initialize();
        byte[] publicKey = first.merchantPublicKey().getEncoded();

        WechatKeyManager second = new WechatKeyManager(mockProps(), new WechatPayCrypto());
        second.initialize();

        assertArrayEquals(publicKey, second.merchantPublicKey().getEncoded());
        assertEquals("M-SERIAL", second.merchantSerial());
        assertEquals("P-SERIAL", second.platformSerial());
        assertNotNull(second.platformPrivateKey());
    }

    @Test
    void real_mode_requires_key_files() {
        WechatPayProperties props = mockProps();
        props.setMode("real");
        props.setMerchantPrivateKeyPath(tempDir.resolve("missing-merchant.pem").toString());
        props.setPlatformPublicKeyPath(tempDir.resolve("missing-platform.pem").toString());

        WechatKeyManager manager = new WechatKeyManager(props, new WechatPayCrypto());

        assertThrows(WechatPayException.class, manager::initialize);
    }

    @Test
    void rejects_api_v3_key_with_wrong_length() {
        WechatPayProperties props = mockProps();
        props.setApiV3Key("too-short");

        WechatKeyManager manager = new WechatKeyManager(props, new WechatPayCrypto());

        assertThrows(IllegalStateException.class, manager::initialize);
    }
}
