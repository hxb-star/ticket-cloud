package com.ticketcloud.payment.consumer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.WechatPayClient;
import com.ticketcloud.payment.wechat.WechatPayException;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class OrderCancelledConsumer {

    private static final Logger log = LoggerFactory.getLogger(OrderCancelledConsumer.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final PaymentService paymentService;
    private final WechatPayClient wechatPayClient;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;

    public OrderCancelledConsumer(PaymentService paymentService,
                                  WechatPayClient wechatPayClient,
                                  ObjectMapper objectMapper,
                                  MeterRegistry meterRegistry) {
        this.paymentService = paymentService;
        this.wechatPayClient = wechatPayClient;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
    }

    @KafkaListener(topics = "ticket.order.cancelled")
    public void onOrderCancelled(String payload, Acknowledgment ack) throws Exception {
        Map<String, Object> event = objectMapper.readValue(payload, MAP_TYPE);
        String orderNo = String.valueOf(event.get("orderNo"));
        Payment payment = paymentService.findActiveInit(orderNo);
        if (payment == null) {
            ack.acknowledge();
            return;
        }

        try {
            wechatPayClient.close(payment.getPaymentNo());
            paymentService.markClosed(payment.getPaymentNo(), "CLOSED");
            meterRegistry.counter("ticket.payment.close", "result", "success").increment();
            log.info("已关闭微信支付单 orderNo={} paymentNo={}", orderNo, payment.getPaymentNo());
        } catch (WechatPayException e) {
            if ("ORDERPAID".equals(e.getCode())) {
                log.warn("关单时发现已支付，等待回调/查单处理 orderNo={} paymentNo={}",
                        orderNo, payment.getPaymentNo());
                meterRegistry.counter("ticket.payment.close", "result", "order_paid").increment();
                ack.acknowledge();
                return;
            }
            throw e;
        }
        ack.acknowledge();
    }
}
