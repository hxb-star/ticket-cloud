package com.ticketcloud.order.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.result.ResultChecks;
import com.ticketcloud.order.client.AccountClient;
import com.ticketcloud.order.dto.PaymentSucceededEvent;
import com.ticketcloud.order.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;

//这里是kafka的消费者，监听支付成功事件
@Component
public class PaymentSucceededConsumer {

    private static final Logger log = LoggerFactory.getLogger(PaymentSucceededConsumer.class);

    private final OrderService orderService;
    private final AccountClient accountClient;
    private final ObjectMapper objectMapper;

    public PaymentSucceededConsumer(OrderService orderService,
                                    AccountClient accountClient,
                                    ObjectMapper objectMapper) {
        this.orderService = orderService;
        this.accountClient = accountClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 支付成功事件分两步处理，中间状态 PAID_UNSETTLED 是关键：
     *
     * ① PENDING_PAYMENT → PAID_UNSETTLED（条件 UPDATE，抢占处理权）
     * ② 扣款成功 → PAID_UNSETTLED → PAID
     *
     * 原实现直接置 PAID 再扣款：扣款失败后消息重投，第二次 markPaid 匹配 0 行，
     * 被当成「重复消息」ack，扣款永远不会重试。
     *
     * ack 语义：
     * - PAID / COMPLETED / REFUNDED → 真正的重复投递，ack
     * - PAID_UNSETTLED → 上次只完成了第一步，继续扣款
     * - CANCELLED / 订单不存在 → 钱已到账但订单不可结算，抛异常进 DLT，人工对账
     */
    @KafkaListener(topics = "ticket.payment.succeeded")
    public void onPaymentSucceeded(String payload, Acknowledgment ack) throws Exception {
        PaymentSucceededEvent event = objectMapper.readValue(payload, PaymentSucceededEvent.class);
        String orderNo = event.getOrderNo();

        if (!orderService.markPaidUnsettled(orderNo, LocalDateTime.now())) {
            String status = orderService.findStatus(orderNo);
            if (OrderService.STATUS_PAID_UNSETTLED.equals(status)) {
                // 上次投递已经置了中间态，但扣款没有完成 —— 继续扣
                log.warn("订单处于 PAID_UNSETTLED，重试扣款 orderNo={}", orderNo);
            } else if (isSettled(status)) {
                log.info("重复的支付事件，已完成结算，跳过 orderNo={} status={}", orderNo, status);
                ack.acknowledge();
                return;
            } else {
                // 用户已经在支付渠道付了钱，但订单已取消或不存在：不能静默 ack
                throw new IllegalStateException(
                        "支付事件无法落单，需要人工对账 orderNo=" + orderNo + " status=" + status);
            }
        }

        try {
            // AccountClient 有 Sentinel 兜底：调用失败返回 SERVICE_UNAVAILABLE 而不是抛异常，
            // 必须显式检查，否则扣款失败会被当成成功。
            //
            // orderNo 是 account-service 的幂等键：重复调用不会重复扣钱。
            // 因此即使扣款成功、markSettled 却失败，下一次重投也只会重放一次
            // 「已扣款 → 成功」，而不是再扣一笔。
            ResultChecks.check(accountClient.deduct(Map.of(
                    "userId", event.getUserId(),
                    "amount", event.getAmount(),
                    "orderNo", orderNo)));
        } catch (RuntimeException e) {
            // 订单停在 PAID_UNSETTLED，重投时会再次进入上面的分支继续扣款。
            // 重试耗尽后进 <topic>.DLT，需要人工对账。
            log.error("订单已到账但扣款失败，将重试 orderNo={}", orderNo, e);
            throw e;
        }

        if (!orderService.markSettled(orderNo)) {
            IllegalStateException e = new IllegalStateException(
                    "扣款成功但订单状态推进失败 orderNo=" + orderNo);
            log.error("扣款成功但订单状态推进失败，需要人工核对 orderNo={}", orderNo, e);
            throw e;
        }

        log.info("订单已支付并完成扣款 orderNo={}", orderNo);
        ack.acknowledge();
    }

    /** 这些状态说明支付事件已经被完整处理过（扣款已完成或无需再扣）。 */
    private static boolean isSettled(String status) {
        return OrderService.STATUS_PAID.equals(status)
                || OrderService.STATUS_COMPLETED.equals(status)
                || OrderService.STATUS_REFUNDED.equals(status);
    }
}
