package com.ticketcloud.payment.wechat;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.PublicKey;

@Component
public class WechatKeyManager {

    private final WechatPayProperties props;
    private final WechatPayCrypto crypto;

    private PrivateKey merchantPrivateKey;
    private PublicKey merchantPublicKey;
    private PrivateKey platformPrivateKey;
    private PublicKey platformPublicKey;

    public WechatKeyManager(WechatPayProperties props, WechatPayCrypto crypto) {
        this.props = props;
        this.crypto = crypto;
    }

    @PostConstruct
    public void initialize() {
        validateApiV3Key();
        if (props.isMock()) {
            initializeMockKeys();
        } else {
            initializeRealKeys();
        }
    }

    private void initializeMockKeys() {
        Path dir = Path.of(props.getKeyDir());
        try {
            Files.createDirectories(dir);
            Path merchantPath = dir.resolve("merchant-private-key.pem");
            Path platformPath = dir.resolve("platform-private-key.pem");
            if (Files.notExists(merchantPath)) {
                var keyPair = crypto.generateKeyPair();
                crypto.writePrivateKey(merchantPath, keyPair.getPrivate());
                crypto.writePublicKey(dir.resolve("merchant-public-key.pem"), keyPair.getPublic());
            }
            if (Files.notExists(platformPath)) {
                var keyPair = crypto.generateKeyPair();
                crypto.writePrivateKey(platformPath, keyPair.getPrivate());
                crypto.writePublicKey(dir.resolve("platform-public-key.pem"), keyPair.getPublic());
            }
            merchantPrivateKey = crypto.readPrivateKey(merchantPath);
            merchantPublicKey = crypto.derivePublicKey(merchantPrivateKey);
            platformPrivateKey = crypto.readPrivateKey(platformPath);
            platformPublicKey = crypto.derivePublicKey(platformPrivateKey);
            // 真实模式由商户平台配置；mock 使用固定串
            if (props.getMerchantSerialNumber() == null || props.getMerchantSerialNumber().isBlank()) {
                props.setMerchantSerialNumber("MOCK-MERCHANT-001");
            }
            if (props.getPlatformSerialNumber() == null || props.getPlatformSerialNumber().isBlank()) {
                props.setPlatformSerialNumber("MOCK-PLATFORM-001");
            }
        } catch (Exception e) {
            throw new IllegalStateException("mock 微信支付密钥初始化失败", e);
        }
    }

    private void initializeRealKeys() {
        if (isBlank(props.getMerchantPrivateKeyPath()) || isBlank(props.getPlatformPublicKeyPath())) {
            throw new IllegalStateException(
                    "real 模式必须配置 ticket.wechatpay.merchant-private-key-path 与 platform-public-key-path");
        }
        merchantPrivateKey = crypto.readPrivateKey(Path.of(props.getMerchantPrivateKeyPath()));
        merchantPublicKey = crypto.derivePublicKey(merchantPrivateKey);
        platformPublicKey = crypto.readPublicKey(Path.of(props.getPlatformPublicKeyPath()));
    }

    private void validateApiV3Key() {
        if (props.getApiV3Key() == null
                || props.getApiV3Key().getBytes(StandardCharsets.UTF_8).length != 32) {
            throw new IllegalStateException("ticket.wechatpay.api-v3-key 必须是 32 字节");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public PrivateKey merchantPrivateKey() { return merchantPrivateKey; }
    public PublicKey merchantPublicKey() { return merchantPublicKey; }
    public PrivateKey platformPrivateKey() { return platformPrivateKey; }
    public PublicKey platformPublicKey() { return platformPublicKey; }
    public String merchantSerial() { return props.getMerchantSerialNumber(); }
    public String platformSerial() { return props.getPlatformSerialNumber(); }
}
