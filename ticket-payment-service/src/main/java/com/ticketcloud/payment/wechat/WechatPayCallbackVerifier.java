package com.ticketcloud.payment.wechat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.WechatNotifyRequest;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
public class WechatPayCallbackVerifier {

    private static final long MAX_CLOCK_SKEW_SECONDS = 300;

    private final WechatPayProperties props;
    private final WechatPayCrypto crypto;
    private final WechatPaySigner signer;
    private final WechatKeyManager keys;
    private final ObjectMapper objectMapper;

    public WechatPayCallbackVerifier(WechatPayProperties props,
                                     WechatPayCrypto crypto,
                                     WechatPaySigner signer,
                                     WechatKeyManager keys,
                                     ObjectMapper objectMapper) {
        this.props = props;
        this.crypto = crypto;
        this.signer = signer;
        this.keys = keys;
        this.objectMapper = objectMapper;
    }

    /**
     * 返回 null 表示事件类型不需要处理（仍然验签成功）。
     */
    public WechatTransaction verify(String rawBody, String signature, String timestamp,
                                    String nonce, String serial) {
        long ts;
        try {
            ts = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new WechatPayException(401, "SIGN_ERROR", "回调时间戳格式错误");
        }
        if (Math.abs(Instant.now().getEpochSecond() - ts) > MAX_CLOCK_SKEW_SECONDS) {
            throw new WechatPayException(401, "SIGN_ERROR", "回调时间戳超出允许范围");
        }
        if (props.isMock() && !keys.platformSerial().equals(serial)) {
            throw new WechatPayException(401, "SIGN_ERROR", "平台证书序列号不匹配");
        }
        String message = timestamp + "\n" + nonce + "\n" + rawBody + "\n";
        if (!crypto.verify(message, signature, keys.platformPublicKey())) {
            throw new WechatPayException(401, "SIGN_ERROR", "回调签名验证失败");
        }

        WechatNotifyRequest request;
        try {
            request = objectMapper.readValue(rawBody, WechatNotifyRequest.class);
        } catch (Exception e) {
            throw new WechatPayException(400, "PARAM_ERROR", "回调报文解析失败");
        }
        if (!"TRANSACTION.SUCCESS".equals(request.getEventType())) {
            return null;
        }
        try {
            String plain = crypto.decrypt(request.getResource().getCiphertext(),
                    props.getApiV3Key(),
                    request.getResource().getAssociatedData(),
                    request.getResource().getNonce());
            return objectMapper.readValue(plain, WechatTransaction.class);
        } catch (WechatPayException e) {
            throw e;
        } catch (Exception e) {
            throw new WechatPayException(400, "PARAM_ERROR", "回调交易数据解析失败");
        }
    }
}
