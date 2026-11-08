package com.ticketcloud.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultChecks;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.client.OrderClient;
import com.ticketcloud.payment.dto.OrderView;
import com.ticketcloud.payment.dto.PaymentSucceededEvent;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

@RefreshScope
@Service
public class PaymentService {

    public static final String TOPIC_PAYMENT_SUCCEEDED = "ticket.payment.succeeded";

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final PaymentMapper paymentMapper;
    private final OrderClient orderClient;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper objectMapper;
    private final double mockSuccessRate;
    private final MeterRegistry meterRegistry;

    public PaymentService(PaymentMapper paymentMapper,
                          OrderClient orderClient,
                          KafkaTemplate<String, String> kafka,
                          ObjectMapper objectMapper,
                          @Value("${ticket.payment.mock-success-rate:1.0}") double mockSuccessRate,
                          MeterRegistry meterRegistry) {
        this.paymentMapper = paymentMapper;
        this.orderClient = orderClient;
        this.kafka = kafka;
        this.objectMapper = objectMapper;
        this.mockSuccessRate = mockSuccessRate;
        this.meterRegistry = meterRegistry;
    }

    /**
     * 模拟支付。
     *
     * 顺序：先把支付流水落库、再发 Kafka。反过来会有一个窗口——
     * 订单已经转 PAID，但支付流水没写下来。
     */
    public void pay(Long userId, String orderNo, String channel) {
        OrderView order = ResultChecks.value(orderClient.getOrder(orderNo));

        if (!"PENDING_PAYMENT".equals(order.getStatus())) {
            throw new BusinessException(ResultCode.BAD_REQUEST,
                    "订单状态不是待支付，当前为 " + order.getStatus());
        }
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权支付该订单");
        }

        Payment payment = new Payment();
        payment.setPaymentNo(generatePaymentNo());
        payment.setOrderNo(orderNo);
        payment.setUserId(userId);
        payment.setAmount(order.getTotalAmount());
        payment.setChannel(channel == null ? "MOCK" : channel);

        boolean success = ThreadLocalRandom.current().nextDouble() < mockSuccessRate;
        if (!success) {
            payment.setStatus("FAILED");
            paymentMapper.insert(payment);
            meterRegistry.counter("ticket.payment", "result", "failed").increment();
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "支付失败，请重试");
        }

        payment.setStatus("SUCCESS");
        payment.setPaidAt(LocalDateTime.now());
        paymentMapper.insert(payment);

        // key 用 orderNo：同一订单的事件落到同一分区，保证分区内有序。
        // 消息体发 JSON 字符串而不是对象 —— 避免 JsonSerializer 写入的
        // __TypeId__ 头让接收方去加载不存在的类（两个服务的 DTO 包名不同）。
        String payload;
        try {
            payload = objectMapper.writeValueAsString(new PaymentSucceededEvent(
                    payment.getPaymentNo(), orderNo, userId, payment.getAmount()));
        } catch (Exception e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "支付事件序列化失败");
        }
        kafka.send(TOPIC_PAYMENT_SUCCEEDED, orderNo, payload);

        meterRegistry.counter("ticket.payment", "result", "success").increment();
        log.info("支付成功 paymentNo={} orderNo={} amount={}",
                payment.getPaymentNo(), orderNo, payment.getAmount());
    }

    private String generatePaymentNo() {
        return "PAY" + LocalDateTime.now().format(NO_FMT)
                + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }
}
