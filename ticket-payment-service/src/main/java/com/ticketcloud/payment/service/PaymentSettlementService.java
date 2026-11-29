package com.ticketcloud.payment.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.payment.dto.PaymentSucceededEvent;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.ticketcloud.payment.wechat.WechatAmounts;
import com.ticketcloud.payment.wechat.WechatPayException;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Service
public class PaymentSettlementService {

    private static final Logger log = LoggerFactory.getLogger(PaymentSettlementService.class);
    private static final Set<String> TERMINAL_FAILURES =
            Set.of("CLOSED", "REVOKED", "PAYERROR");

    private final PaymentService paymentService;
    private final PaymentMapper paymentMapper;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper objectMapper;
    private final WechatPayProperties props;
    private final MeterRegistry meterRegistry;

    public PaymentSettlementService(PaymentService paymentService,
                                    PaymentMapper paymentMapper,
                                    KafkaTemplate<String, String> kafka,
                                    ObjectMapper objectMapper,
                                    WechatPayProperties props,
                                    MeterRegistry meterRegistry) {
        this.paymentService = paymentService;
        this.paymentMapper = paymentMapper;
        this.kafka = kafka;
        this.objectMapper = objectMapper;
        this.props = props;
        this.meterRegistry = meterRegistry;
    }

    public void settle(WechatTransaction tx) {
        Payment payment = paymentService.findByPaymentNo(tx.getOutTradeNo());
        if (payment == null) {
            throw new WechatPayException(400, "PARAM_ERROR",
                    "支付单不存在: " + tx.getOutTradeNo());
        }
        if (!props.getAppId().equals(tx.getAppid())) {
            throw new WechatPayException(400, "PARAM_ERROR", "appid 不匹配");
        }
        if (!props.getMchId().equals(tx.getMchid())) {
            throw new WechatPayException(400, "PARAM_ERROR", "mchid 不匹配");
        }
        int expectedFen = WechatAmounts.toFen(payment.getAmount());
        int actualFen = tx.getAmount() == null ? -1 : tx.getAmount().getTotal();
        if (expectedFen != actualFen) {
            meterRegistry.counter("ticket.payment.notify", "result", "amount_mismatch").increment();
            throw new WechatPayException(400, "PARAM_ERROR", "支付金额不一致");
        }

        if ("SUCCESS".equals(tx.getTradeState())) {
            if (!"SUCCESS".equals(payment.getStatus())) {
                if ("CLOSED".equals(payment.getStatus()) || "FAILED".equals(payment.getStatus())) {
                    log.warn("迟到的支付成功，本地状态为 {}，以微信为准修正 paymentNo={}",
                            payment.getStatus(), payment.getPaymentNo());
                    meterRegistry.counter("ticket.payment.late_paid").increment();
                }
                Payment patch = new Payment();
                patch.setStatus("SUCCESS");
                patch.setTradeState("SUCCESS");
                patch.setTransactionId(tx.getTransactionId());
                patch.setPaidAt(LocalDateTime.now());
                paymentMapper.update(patch, Wrappers.<Payment>lambdaUpdate()
                        .eq(Payment::getPaymentNo, tx.getOutTradeNo())
                        .ne(Payment::getStatus, "SUCCESS"));
            }
            publishIfNeeded(tx.getOutTradeNo());
        } else if (TERMINAL_FAILURES.contains(tx.getTradeState())) {
            paymentService.markClosed(tx.getOutTradeNo(), tx.getTradeState());
        }
    }

    /** 对账补发入口：与结算内部共用同一套「已发布则跳过」的逻辑。 */
    public void republishIfNeeded(String paymentNo) {
        publishIfNeeded(paymentNo);
    }

    private void publishIfNeeded(String paymentNo) {
        Payment current = paymentService.findByPaymentNo(paymentNo);
        if (current == null || Boolean.TRUE.equals(current.getEventPublished())) {
            return;
        }
        String payload;
        try {
            payload = objectMapper.writeValueAsString(new PaymentSucceededEvent(
                    current.getPaymentNo(), current.getOrderNo(),
                    current.getUserId(), current.getAmount()));
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "支付事件序列化失败", e);
        }
        try {
            kafka.send(PaymentService.TOPIC_PAYMENT_SUCCEEDED,
                    current.getOrderNo(), payload).get(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "支付事件发送失败，请稍后重试", e);
        }
        Payment flag = new Payment();
        flag.setEventPublished(true);
        paymentMapper.update(flag, Wrappers.<Payment>lambdaUpdate()
                .eq(Payment::getPaymentNo, paymentNo));
    }
}
