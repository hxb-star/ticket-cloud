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
    private final PaymentRefundService refundService;
    private final MeterRegistry meterRegistry;

    public PaymentReconcileJob(PaymentService paymentService,
                               WechatPayClient wechatPayClient,
                               PaymentSettlementService settlementService,
                               PaymentRefundService refundService,
                               MeterRegistry meterRegistry) {
        this.paymentService = paymentService;
        this.wechatPayClient = wechatPayClient;
        this.settlementService = settlementService;
        this.refundService = refundService;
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

        // 兜底：主动查单先置 SUCCESS 再发 Kafka，若发送失败流水会停在
        // SUCCESS + event_published=0，不会被 INIT 候选捞到。这里补发，避免
        // 钱已到账但订单一直卡在 PENDING_PAYMENT。
        for (Payment payment : paymentService.findUnpublishedSuccess(50)) {
            try {
                settlementService.republishIfNeeded(payment.getPaymentNo());
                meterRegistry.counter("ticket.payment.reconcile", "result", "republished").increment();
            } catch (Exception e) {
                log.warn("补发支付成功事件失败 paymentNo={}", payment.getPaymentNo(), e);
                meterRegistry.counter("ticket.payment.reconcile", "result", "republish_error").increment();
            }
        }

        // 退款同步响应只代表「已受理」，PROCESSING 的退款单靠这里查单收尾。
        refundService.reconcileRefunding(50);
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
