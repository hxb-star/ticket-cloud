package com.ticketcloud.payment.wechat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;

@Component
public class WechatPayHttpClient {

    private final RestClient restClient;
    private final WechatPayProperties props;
    private final WechatPaySigner signer;
    private final WechatKeyManager keys;
    private final ObjectMapper objectMapper;

    public WechatPayHttpClient(RestClient.Builder builder,
                               WechatPayProperties props,
                               WechatPaySigner signer,
                               WechatKeyManager keys,
                               ObjectMapper objectMapper) {
        this.restClient = builder.build();
        this.props = props;
        this.signer = signer;
        this.keys = keys;
        this.objectMapper = objectMapper;
    }

    public String execute(HttpMethod method, String path, Object body) {
        String bodyJson = body == null ? "" : write(body);
        URI uri = URI.create(props.getBaseUrl() + path);
        String signPath = uri.getRawPath()
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        String authorization = signer.authorization(
                method.name(), signPath, bodyJson, props.getMchId(),
                keys.merchantSerial(), keys.merchantPrivateKey());

        RestClient.RequestBodySpec spec = restClient.method(method).uri(uri)
                .header("Authorization", authorization)
                .header("Accept", "application/json");
        if (!bodyJson.isEmpty()) {
            spec = spec.contentType(MediaType.APPLICATION_JSON).body(bodyJson);
        }

        return spec.exchange((request, response) -> {
            String responseBody = response.bodyTo(String.class);
            String safeBody = responseBody == null ? "" : responseBody;
            String expectedSerial = props.isMock() ? keys.platformSerial() : null;
            signer.verifyResponse(response.getHeaders(), safeBody,
                    keys.platformPublicKey(), expectedSerial);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw error(response.getStatusCode().value(), safeBody);
            }
            return safeBody;
        });
    }

    private String write(Object body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "请求序列化失败", e);
        }
    }

    private WechatPayException error(int statusCode, String body) {
        try {
            JsonNode node = objectMapper.readTree(body);
            return new WechatPayException(statusCode,
                    node.path("code").asText("SYSTEM_ERROR"),
                    node.path("message").asText("微信支付接口调用失败"));
        } catch (Exception e) {
            return new WechatPayException(statusCode, "SYSTEM_ERROR", "微信支付接口调用失败");
        }
    }
}
