package com.ticketcloud.payment.wechat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.NativePrepayRequest;
import com.ticketcloud.payment.dto.wechat.NativePrepayResponse;
import com.ticketcloud.payment.dto.wechat.RefundRequest;
import com.ticketcloud.payment.dto.wechat.RefundResponse;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class WechatPayClient {

    private final WechatPayHttpClient http;
    private final WechatPayProperties props;
    private final ObjectMapper objectMapper;

    public WechatPayClient(WechatPayHttpClient http,
                           WechatPayProperties props,
                           ObjectMapper objectMapper) {
        this.http = http;
        this.props = props;
        this.objectMapper = objectMapper;
    }

    public NativePrepayResponse prepayNative(NativePrepayRequest request) {
        String json = http.execute(HttpMethod.POST, "/v3/pay/transactions/native", request);
        return read(json, NativePrepayResponse.class);
    }

    public WechatTransaction queryByOutTradeNo(String outTradeNo) {
        String path = "/v3/pay/transactions/out-trade-no/" + outTradeNo
                + "?mchid=" + props.getMchId();
        String json = http.execute(HttpMethod.GET, path, null);
        return read(json, WechatTransaction.class);
    }

    public void close(String outTradeNo) {
        String path = "/v3/pay/transactions/out-trade-no/" + outTradeNo + "/close";
        http.execute(HttpMethod.POST, path, Map.of("mchid", props.getMchId()));
    }

    /** 申请全额退款。out_refund_no 是幂等键，重复调用不会重复退款。 */
    public RefundResponse refund(RefundRequest request) {
        String json = http.execute(HttpMethod.POST, "/v3/refund/domestic/refunds", request);
        return read(json, RefundResponse.class);
    }

    /** 查询退款单，用于同步响应为 PROCESSING 时收尾。 */
    public RefundResponse queryRefund(String outRefundNo) {
        String json = http.execute(HttpMethod.GET,
                "/v3/refund/domestic/refunds/" + outRefundNo, null);
        return read(json, RefundResponse.class);
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "微信应答解析失败", e);
        }
    }
}
