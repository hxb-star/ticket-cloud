package com.ticketcloud.payment.controller;

import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.service.PaymentSettlementService;
import com.ticketcloud.payment.wechat.WechatPayCallbackVerifier;
import com.ticketcloud.payment.wechat.WechatPayException;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/payment")
public class PaymentNotifyController {

    private static final Logger log = LoggerFactory.getLogger(PaymentNotifyController.class);

    private final WechatPayCallbackVerifier verifier;
    private final PaymentSettlementService settlementService;
    private final MeterRegistry meterRegistry;

    public PaymentNotifyController(WechatPayCallbackVerifier verifier,
                                   PaymentSettlementService settlementService,
                                   MeterRegistry meterRegistry) {
        this.verifier = verifier;
        this.settlementService = settlementService;
        this.meterRegistry = meterRegistry;
    }

    @PostMapping("/notify/wechat")
    public ResponseEntity<Map<String, String>> notify(
            @RequestBody String body,
            @RequestHeader(name = "Wechatpay-Signature", required = false) String signature,
            @RequestHeader(name = "Wechatpay-Timestamp", required = false) String timestamp,
            @RequestHeader(name = "Wechatpay-Nonce", required = false) String nonce,
            @RequestHeader(name = "Wechatpay-Serial", required = false) String serial) {
        if (signature == null || timestamp == null || nonce == null || serial == null) {
            return ResponseEntity.status(401)
                    .body(Map.of("code", "FAIL", "message", "缺少签名头"));
        }
        try {
            WechatTransaction tx = verifier.verify(body, signature, timestamp, nonce, serial);
            if (tx != null) {
                settlementService.settle(tx);
            }
            meterRegistry.counter("ticket.payment.notify", "result", "success").increment();
            return ResponseEntity.ok(Map.of("code", "SUCCESS", "message", "成功"));
        } catch (WechatPayException e) {
            log.warn("微信回调处理失败 code={} message={}", e.getCode(), e.getMessage());
            meterRegistry.counter("ticket.payment.notify", "result", "failed").increment();
            return ResponseEntity.status(e.getHttpStatus())
                    .body(Map.of("code", "FAIL", "message", e.getMessage()));
        } catch (Exception e) {
            log.error("微信回调处理异常", e);
            meterRegistry.counter("ticket.payment.notify", "result", "error").increment();
            return ResponseEntity.status(500)
                    .body(Map.of("code", "FAIL", "message", "系统繁忙"));
        }
    }
}
