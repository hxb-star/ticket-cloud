package com.ticketcloud.payment.wechat.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.wechat.NativePrepayRequest;
import com.ticketcloud.payment.dto.wechat.RefundRequest;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.function.Supplier;

@RestController
@RequestMapping("/mock/wechatpay/v3")
@ConditionalOnProperty(name = "ticket.wechatpay.mode", havingValue = "mock")
public class MockWechatPayController {

    private final WechatPayProperties props;
    private final WechatPaySigner signer;
    private final WechatKeyManager keys;
    private final ObjectMapper objectMapper;
    private final PaymentService paymentService;

    public MockWechatPayController(WechatPayProperties props,
                                   WechatPaySigner signer,
                                   WechatKeyManager keys,
                                   ObjectMapper objectMapper,
                                   PaymentService paymentService) {
        this.props = props;
        this.signer = signer;
        this.keys = keys;
        this.objectMapper = objectMapper;
        this.paymentService = paymentService;
    }

    @PostMapping("/pay/transactions/native")
    public ResponseEntity<String> nativePrepay(HttpServletRequest request, @RequestBody String body) {
        return execute(request, body, () -> {
            NativePrepayRequest prepay = read(body, NativePrepayRequest.class);
            Payment payment = paymentService.findByPaymentNo(prepay.getOutTradeNo());
            if (payment == null) {
                return signed(404, error("ORDERNOTEXIST", "订单不存在"));
            }
            if (prepay.getAmount() == null
                    || prepay.getAmount().getTotal() != WechatAmounts.toFen(payment.getAmount())) {
                return signed(400, error("PARAM_ERROR", "金额不一致"));
            }
            return signed(200, json(Map.of(
                    "code_url", "weixin://wxpay/bizpayurl?pr=MOCK" + prepay.getOutTradeNo())));
        });
    }

    @GetMapping("/pay/transactions/out-trade-no/{outTradeNo}")
    public ResponseEntity<String> query(HttpServletRequest request,
                                        @PathVariable String outTradeNo,
                                        @RequestParam String mchid) {
        return execute(request, "", () -> {
            if (!props.getMchId().equals(mchid)) {
                return signed(400, error("PARAM_ERROR", "mchid 不匹配"));
            }
            Payment payment = paymentService.findByPaymentNo(outTradeNo);
            if (payment == null) {
                return signed(404, error("ORDERNOTEXIST", "订单不存在"));
            }
            WechatTransaction tx = new WechatTransaction();
            tx.setAppid(props.getAppId());
            tx.setMchid(props.getMchId());
            tx.setOutTradeNo(payment.getPaymentNo());
            tx.setTransactionId("MOCK" + payment.getPaymentNo());
            tx.setTradeType("NATIVE");
            tx.setTradeState(mapTradeState(payment));
            tx.setAmount(new WechatTransaction.Amount(
                    WechatAmounts.toFen(payment.getAmount()), "CNY"));
            tx.setSuccessTime(payment.getPaidAt() == null ? null : payment.getPaidAt().toString());
            return signed(200, json(tx));
        });
    }

    @PostMapping("/pay/transactions/out-trade-no/{outTradeNo}/close")
    public ResponseEntity<String> close(HttpServletRequest request,
                                        @PathVariable String outTradeNo,
                                        @RequestBody(required = false) String body) {
        return execute(request, body == null ? "" : body, () -> {
            Payment payment = paymentService.findByPaymentNo(outTradeNo);
            if (payment == null) {
                return signed(404, error("ORDERNOTEXIST", "订单不存在"));
            }
            if ("SUCCESS".equals(payment.getStatus())) {
                return signed(400, error("ORDERPAID", "订单已支付"));
            }
            paymentService.markClosed(outTradeNo, "CLOSED");
            return signed(204, "");
        });
    }

    /**
     * 模拟申请退款。与真实微信一致：只做校验并返回受理结果，不修改本地 payment 表——
     * 退款状态由 payment-service 的 PaymentRefundService 根据响应推进。
     */
    @PostMapping("/refund/domestic/refunds")
    public ResponseEntity<String> refund(HttpServletRequest request, @RequestBody String body) {
        return execute(request, body, () -> {
            RefundRequest req = read(body, RefundRequest.class);
            Payment payment = paymentService.findByPaymentNo(req.getOutTradeNo());
            if (payment == null) {
                return signed(404, error("RESOURCE_NOT_EXISTS", "支付单不存在"));
            }
            if (!"SUCCESS".equals(payment.getStatus())) {
                return signed(400, error("NOT_ENOUGH", "支付单未支付，不能退款"));
            }
            int total = WechatAmounts.toFen(payment.getAmount());
            if (req.getAmount() == null
                    || req.getAmount().getTotal() != total
                    || req.getAmount().getRefund() != total) {
                return signed(400, error("PARAM_ERROR", "退款金额不一致"));
            }
            return signed(200, json(refundBody(payment, req.getOutRefundNo(), "SUCCESS")));
        });
    }

    /** 模拟查询退款单。支付流水已退成功则返回 SUCCESS，否则 PROCESSING。 */
    @GetMapping("/refund/domestic/refunds/{outRefundNo}")
    public ResponseEntity<String> refundQuery(HttpServletRequest request,
                                              @PathVariable String outRefundNo) {
        return execute(request, "", () -> {
            if (!outRefundNo.startsWith("RF")) {
                return signed(404, error("RESOURCE_NOT_EXISTS", "退款单不存在"));
            }
            Payment payment = paymentService.findByPaymentNo(outRefundNo.substring(2));
            if (payment == null) {
                return signed(404, error("RESOURCE_NOT_EXISTS", "退款单不存在"));
            }
            String status = "SUCCESS".equals(payment.getRefundStatus())
                    ? "SUCCESS" : "PROCESSING";
            return signed(200, json(refundBody(payment, outRefundNo, status)));
        });
    }

    private Map<String, Object> refundBody(Payment payment, String outRefundNo, String status) {
        int total = WechatAmounts.toFen(payment.getAmount());
        return Map.of(
                "refund_id", "MOCKRF" + outRefundNo,
                "out_refund_no", outRefundNo,
                "out_trade_no", payment.getPaymentNo(),
                "status", status,
                "amount", Map.of("total", total, "refund", total));
    }

    private ResponseEntity<String> execute(HttpServletRequest request, String body,
                                           Supplier<ResponseEntity<String>> action) {
        try {
            if (!isLoopback(request.getRemoteAddr())) {
                return signed(403, error("FORBIDDEN", "mock 网关只允许本机访问"));
            }
            String path = request.getRequestURI()
                    + (request.getQueryString() == null ? "" : "?" + request.getQueryString());
            signer.verifyRequest(request.getHeader("Authorization"), request.getMethod(),
                    path, body, props.getMchId(), keys.merchantPublicKey());
            return action.get();
        } catch (WechatPayException e) {
            return signed(e.getHttpStatus(), error(e.getCode(), e.getMessage()));
        } catch (Exception e) {
            return signed(500, error("SYSTEM_ERROR", "mock 网关处理失败"));
        }
    }

    private boolean isLoopback(String remoteAddr) {
        return "127.0.0.1".equals(remoteAddr)
                || "::1".equals(remoteAddr)
                || "0:0:0:0:0:0:0:1".equals(remoteAddr);
    }

    private ResponseEntity<String> signed(int status, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        signer.signResponseHeaders(headers, body, keys.platformSerial(), keys.platformPrivateKey());
        return ResponseEntity.status(status).headers(headers).body(body);
    }

    /**
     * 优先相信 trade_state：手工演练主动查单时，可以直接把本地 trade_state
     * 改成 SUCCESS 而保留 status=INIT，模拟「微信侧已支付、本地还没收到回调」。
     */
    private String mapTradeState(Payment payment) {
        if ("SUCCESS".equals(payment.getTradeState())) {
            return "SUCCESS";
        }
        return switch (payment.getStatus()) {
            case "SUCCESS" -> "SUCCESS";
            case "CLOSED" -> "CLOSED";
            case "FAILED" -> "PAYERROR";
            default -> "NOTPAY";
        };
    }

    private String error(String code, String message) {
        return json(Map.of("code", code, "message", message));
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "序列化失败", e);
        }
    }

    private <T> T read(String body, Class<T> type) {
        try {
            return objectMapper.readValue(body, type);
        } catch (Exception e) {
            throw new WechatPayException(400, "PARAM_ERROR", "请求解析失败", e);
        }
    }
}
