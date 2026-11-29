package com.ticketcloud.order.client;

import com.ticketcloud.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

@FeignClient(name = "ticket-payment-service", fallbackFactory = PaymentClientFallbackFactory.class)
public interface PaymentClient {

    /** 微信已收款但订单不可结算时发起全额退款。 */
    @PostMapping("/internal/payment/refund")
    Result<Void> refund(@RequestBody Map<String, Object> body);
}
