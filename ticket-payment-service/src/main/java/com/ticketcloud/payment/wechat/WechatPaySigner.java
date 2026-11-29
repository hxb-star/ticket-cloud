package com.ticketcloud.payment.wechat;

import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class WechatPaySigner {

    private static final String AUTH_PREFIX = "WECHATPAY2-SHA256-RSA2048 ";
    private static final long MAX_CLOCK_SKEW_SECONDS = 300;

    private final WechatPayCrypto crypto;

    public WechatPaySigner(WechatPayCrypto crypto) {
        this.crypto = crypto;
    }

    public String authorization(String method, String path, String body,
                                String mchId, String serial, PrivateKey privateKey) {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String message = message(method, path, timestamp, nonce, body);
        String signature = crypto.sign(message, privateKey);
        return AUTH_PREFIX
                + "mchid=\"" + mchId + "\","
                + "nonce_str=\"" + nonce + "\","
                + "signature=\"" + signature + "\","
                + "timestamp=\"" + timestamp + "\","
                + "serial_no=\"" + serial + "\"";
    }

    public void verifyRequest(String authorization, String method, String path, String body,
                              String expectedMchId, PublicKey publicKey) {
        Map<String, String> params = parse(authorization);
        if (!expectedMchId.equals(params.get("mchid"))) {
            throw new WechatPayException(401, "SIGN_ERROR", "mchid 不匹配");
        }
        long requestTime;
        try {
            requestTime = Long.parseLong(params.get("timestamp"));
        } catch (Exception e) {
            throw new WechatPayException(401, "SIGN_ERROR", "请求时间戳格式错误");
        }
        long now = System.currentTimeMillis() / 1000;
        if (Math.abs(now - requestTime) > MAX_CLOCK_SKEW_SECONDS) {
            throw new WechatPayException(401, "SIGN_ERROR", "请求时间戳超出允许范围");
        }
        String message = message(method, path, params.get("timestamp"), params.get("nonce_str"), body);
        if (!crypto.verify(message, params.get("signature"), publicKey)) {
            throw new WechatPayException(401, "SIGN_ERROR", "请求签名验证失败");
        }
    }

    public void verifyResponse(HttpHeaders headers, String body, PublicKey publicKey, String expectedSerial) {
        String timestamp = headers.getFirst("Wechatpay-Timestamp");
        String nonce = headers.getFirst("Wechatpay-Nonce");
        String signature = headers.getFirst("Wechatpay-Signature");
        String serial = headers.getFirst("Wechatpay-Serial");
        if (timestamp == null || nonce == null || signature == null) {
            throw new WechatPayException(401, "SIGN_ERROR", "微信应答缺少签名头");
        }
        long now = System.currentTimeMillis() / 1000;
        long responseTime;
        try {
            responseTime = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new WechatPayException(401, "SIGN_ERROR", "微信应答时间戳格式错误");
        }
        if (Math.abs(now - responseTime) > MAX_CLOCK_SKEW_SECONDS) {
            throw new WechatPayException(401, "SIGN_ERROR", "微信应答时间戳超出允许范围");
        }
        if (expectedSerial != null && !expectedSerial.isBlank() && !expectedSerial.equals(serial)) {
            throw new WechatPayException(401, "SIGN_ERROR", "微信平台证书序列号不匹配");
        }
        String message = timestamp + "\n" + nonce + "\n" + body + "\n";
        if (!crypto.verify(message, signature, publicKey)) {
            throw new WechatPayException(401, "SIGN_ERROR", "微信应答签名验证失败");
        }
    }

    public void signResponseHeaders(HttpHeaders headers, String body, String serial, PrivateKey privateKey) {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String signature = crypto.sign(timestamp + "\n" + nonce + "\n" + body + "\n", privateKey);
        headers.set("Wechatpay-Timestamp", timestamp);
        headers.set("Wechatpay-Nonce", nonce);
        headers.set("Wechatpay-Signature", signature);
        headers.set("Wechatpay-Serial", serial);
    }

    private String message(String method, String path, String timestamp, String nonce, String body) {
        return method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n" + body + "\n";
    }

    private Map<String, String> parse(String authorization) {
        if (authorization == null || !authorization.startsWith(AUTH_PREFIX)) {
            throw new WechatPayException(401, "SIGN_ERROR", "Authorization 头格式错误");
        }
        Map<String, String> params = new HashMap<>();
        for (String part : authorization.substring(AUTH_PREFIX.length()).split(",")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                params.put(part.substring(0, eq).trim(),
                        part.substring(eq + 1).trim().replace("\"", ""));
            }
        }
        return params;
    }
}
