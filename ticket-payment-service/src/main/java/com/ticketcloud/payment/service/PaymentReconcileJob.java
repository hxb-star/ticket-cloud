package com.ticketcloud.payment.service;

import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.wechat.WechatPayClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

@Component
public class PaymentReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconcileJob.class);
    private static final Set<String> TERMINAL_FAILURES =
            Set.of("CLOSED", "REVOKED", "PAYERROR");

    private final PaymentService paymentService;
    private final WechatPayClient wechatPayClient;
    private final PaymentSettlementService settlementService;
    private final MeterRegistry meterRegistry;

    public PaymentReconcileJob(PaymentService paymentService,
                               WechatPayClient wechatPayClient,
                               PaymentSettlementService settlementService,
                               MeterRegistry meterRegistry) {
        this.paymentService = paymentService;
        this.wechatPayClient = wechatPayClient;
        this.settlementService = settlementService;
        this.meterRegistry = meterRegistry;
    }

    @Scheduled(fixedDelayString = "${ticket.wechatpay.reconcile-interval-ms:30000}")
    public void reconcile() {
        List<Payment> candidates = paymentService.findReconcileCandidates(50);
        for (Payment payment : candidates) {
            try {
                reconcileOne(payment);
            } catch (Exception e) {
                log.warn("主动查单失败 paymentNo={}", payment.getPaymentNo(), e);
                meterRegistry.counter("ticket.payment.reconcile", "result", "error").increment();
            }
        }
    }

    void reconcileOne(Payment payment) {
        WechatTransaction tx = wechatPayClient.queryByOutTradeNo(payment.getPaymentNo());
        if (tx == null) {
            return;
        }
        if ("SUCCESS".equals(tx.getTradeState())) {
            settlementService.settle(tx);
            log.info("主动查单结算成功 paymentNo={} orderNo={}",
                    payment.getPaymentNo(), payment.getOrderNo());
            meterRegistry.counter("ticket.payment.reconcile", "result", "settled").increment();
        } else if (TERMINAL_FAILURES.contains(tx.getTradeState())) {
            paymentService.markClosed(payment.getPaymentNo(), tx.getTradeState());
            meterRegistry.counter("ticket.payment.reconcile", "result", "closed").increment();
        }
    }
}
