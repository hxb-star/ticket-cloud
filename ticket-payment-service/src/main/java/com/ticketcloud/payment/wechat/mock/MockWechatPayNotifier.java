package com.ticketcloud.payment.wechat.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.dto.wechat.WechatNotifyRequest;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.wechat.WechatKeyManager;
import com.ticketcloud.payment.wechat.WechatPayCrypto;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import com.ticketcloud.payment.wechat.WechatPaySigner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.UUID;

@Component
@ConditionalOnProperty(name = "ticket.wechatpay.mode", havingValue = "mock")
public class MockWechatPayNotifier {

    private final WechatPayProperties props;
    private final WechatPayCrypto crypto;
    private final WechatPaySigner signer;
    private final WechatKeyManager keys;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public MockWechatPayNotifier(WechatPayProperties props,
                                 WechatPayCrypto crypto,
                                 WechatPaySigner signer,
                                 WechatKeyManager keys,
                                 ObjectMapper objectMapper,
                                 RestClient.Builder builder) {
        this.props = props;
        this.crypto = crypto;
        this.signer = signer;
        this.keys = keys;
        this.objectMapper = objectMapper;
        this.restClient = builder.build();
    }

    public void notify(WechatTransaction transaction) {
        try {
            String nonce = nonce();
            String ciphertext = crypto.encrypt(objectMapper.writeValueAsString(transaction),
                    props.getApiV3Key(), "transaction", nonce);
            WechatNotifyRequest request = new WechatNotifyRequest();
            request.setId("MOCK-" + UUID.randomUUID());
            request.setEventType("TRANSACTION.SUCCESS");
            request.setResourceType("encrypt-resource");
            request.setResource(new WechatNotifyRequest.Resource(
                    "transaction", "AEAD_AES_256_GCM", ciphertext, "transaction", nonce));
            String body = objectMapper.writeValueAsString(request);

            String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
            String headerNonce = nonce();
            String signature = crypto.sign(timestamp + "\n" + headerNonce + "\n" + body + "\n",
                    keys.platformPrivateKey());

            var response = restClient.post()
                    .uri(props.getNotifyUrl())
                    .header("Content-Type", "application/json")
                    .header("Wechatpay-Signature", signature)
                    .header("Wechatpay-Timestamp", timestamp)
                    .header("Wechatpay-Nonce", headerNonce)
                    .header("Wechatpay-Serial", keys.platformSerial())
                    .body(body)
                    .retrieve()
                    .toEntity(String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR,
                        "模拟回调失败: HTTP " + response.getStatusCode().value());
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "模拟回调发送失败");
        }
    }

    private String nonce() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
