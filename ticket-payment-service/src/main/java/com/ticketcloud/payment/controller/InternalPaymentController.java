package com.ticketcloud.payment.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.payment.service.PaymentRefundService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 服务间内部接口。
 *
 * 路径不在网关路由表里（网关只转发 /api/**），所以外部用户访问不到。
 * 调用方是 order-service 的支付事件消费者：微信已收款但订单已取消/不存在时发起退款。
 * ⚠ 不要挪到 /api/payment 下，否则任何登录用户都能退任意支付单。
 */
@RestController
@RequestMapping("/internal/payment")
public class InternalPaymentController {

    private final PaymentRefundService refundService;

    public InternalPaymentController(PaymentRefundService refundService) {
        this.refundService = refundService;
    }

    @PostMapping("/refund")
    public Result<Void> refund(@RequestBody Map<String, Object> body) {
        String paymentNo = String.valueOf(body.get("paymentNo"));
        String reason = body.get("reason") == null
                ? "订单不可结算" : String.valueOf(body.get("reason"));
        refundService.refund(paymentNo, reason);
        return Result.success();
    }
}
