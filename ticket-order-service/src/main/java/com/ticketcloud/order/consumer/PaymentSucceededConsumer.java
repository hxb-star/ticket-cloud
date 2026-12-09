package com.ticketcloud.order.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.result.ResultChecks;
import com.ticketcloud.order.client.PaymentClient;
import com.ticketcloud.order.dto.PaymentSucceededEvent;
import com.ticketcloud.order.entity.TicketEntity;
import com.ticketcloud.order.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 微信支付成功事件消费者。
 *
 * 资金已经在微信侧收取，本地只做一次状态推进：PENDING_PAYMENT → COMPLETED（并出票）。
 * 条件 UPDATE 承担幂等：重复投递时 completeAndIssue 返回空，再按当前状态决定处理方式。
 *
 * ack 语义：
 * - PAID / COMPLETED / REFUNDED → 重复投递，ack
 * - PENDING_PAYMENT 之外、订单已取消或不存在 → 钱已到账但订单不可结算：
 *   调 payment 服务发起全额退款，成功后订单 CANCELLED → REFUNDED，再 ack
 * - 退款失败 → 抛异常重试，重试耗尽进 DLT（钱不能悬着）
 */
@Component
public class PaymentSucceededConsumer {

    private static final Logger log = LoggerFactory.getLogger(PaymentSucceededConsumer.class);

    private final OrderService orderService;
    private final PaymentClient paymentClient;
    private final ObjectMapper objectMapper;

    public PaymentSucceededConsumer(OrderService orderService,
                                    PaymentClient paymentClient,
                                    ObjectMapper objectMapper) {
        this.orderService = orderService;
        this.paymentClient = paymentClient;
        this.objectMapper = objectMapper;
    }

    public static void main(String[] args) {
        System.out.println(2 % 2);
    }

    @KafkaListener(topics = "ticket.payment.succeeded")
    public void onPaymentSucceeded(String payload, Acknowledgment ack) throws Exception {
        PaymentSucceededEvent event = objectMapper.readValue(payload, PaymentSucceededEvent.class);
        String orderNo = event.getOrderNo();

        List<TicketEntity> tickets =
                orderService.completeAndIssue(orderNo, LocalDateTime.now());
        if (!tickets.isEmpty()) {
            log.info("订单已支付并出票 orderNo={} tickets={}", orderNo, tickets.size());
            ack.acknowledge();
            return;
        }

        String status = orderService.findStatus(orderNo);
        if (isSettled(status)) {
            log.info("重复的支付事件，订单已结算，跳过 orderNo={} status={}", orderNo, status);
            ack.acknowledge();
            return;
        }

        if (status != null && !OrderService.STATUS_CANCELLED.equals(status)) {
            throw new IllegalStateException(
                    "支付事件无法落单，状态未知需要人工处理 orderNo=" + orderNo + " status=" + status);
        }

        // 订单已取消或不存在，但微信已经收了钱：自动全额退款
        refund(orderNo, event.getPaymentNo(), status);
        ack.acknowledge();
    }

    private void refund(String orderNo, String paymentNo, String orderStatus) {
        if (paymentNo == null || paymentNo.isBlank()) {
            throw new IllegalStateException(
                    "支付成功事件缺少 paymentNo，无法退款 orderNo=" + orderNo);
        }
        String reason = orderStatus == null ? "订单不存在，自动退款" : "订单已取消，自动退款";
        ResultChecks.check(paymentClient.refund(Map.of(
                "paymentNo", paymentNo,
                "reason", reason)));

        // 订单不存在时没有状态可推进；已取消的订单记为 REFUNDED。
        if (orderStatus != null) {
            if (!orderService.markRefunded(orderNo)) {
                String current = orderService.findStatus(orderNo);
                if (!OrderService.STATUS_REFUNDED.equals(current)) {
                    throw new IllegalStateException(
                            "退款成功但订单状态推进失败 orderNo=" + orderNo + " status=" + current);
                }
            }
        }
        log.warn("支付成功但订单不可结算，已自动退款 orderNo={} paymentNo={} reason={}",
                orderNo, paymentNo, reason);
    }

    /** 这些状态说明支付事件已经被完整处理过。 */
    private static boolean isSettled(String status) {
        return OrderService.STATUS_PAID.equals(status)
                || OrderService.STATUS_COMPLETED.equals(status)
                || OrderService.STATUS_REFUNDED.equals(status);
    }
}
