package com.ticketcloud.payment.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultChecks;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.client.OrderClient;
import com.ticketcloud.payment.dto.OrderView;
import com.ticketcloud.payment.dto.PaymentStatusResponse;
import com.ticketcloud.payment.dto.PrepayResponse;
import com.ticketcloud.payment.dto.wechat.NativePrepayRequest;
import com.ticketcloud.payment.dto.wechat.NativePrepayResponse;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.ticketcloud.payment.wechat.WechatPayClient;
import com.ticketcloud.payment.wechat.WechatPayException;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

@RefreshScope
@Service
public class PaymentService {

    public static final String TOPIC_PAYMENT_SUCCEEDED = "ticket.payment.succeeded";

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final PaymentMapper paymentMapper;
    private final OrderClient orderClient;
    private final WechatPayClient wechatPayClient;
    private final WechatPayProperties props;
    private final MeterRegistry meterRegistry;

    public PaymentService(PaymentMapper paymentMapper,
                          OrderClient orderClient,
                          WechatPayClient wechatPayClient,
                          WechatPayProperties props,
                          MeterRegistry meterRegistry) {
        this.paymentMapper = paymentMapper;
        this.orderClient = orderClient;
        this.wechatPayClient = wechatPayClient;
        this.props = props;
        this.meterRegistry = meterRegistry;
    }

    public PrepayResponse prepay(Long userId, String orderNo) {
        OrderView order = ResultChecks.value(orderClient.getOrder(orderNo));
        // 先校验归属再校验状态，避免通过 orderNo 探测他人订单状态。
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权支付该订单");
        }
        if (!"PENDING_PAYMENT".equals(order.getStatus())) {
            throw new BusinessException(ResultCode.BAD_REQUEST,
                    "订单状态不是待支付，当前为 " + order.getStatus());
        }
        if (order.getExpireAt() != null && order.getExpireAt().isBefore(LocalDateTime.now())) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "订单已过期，请重新下单");
        }

        // 已有 INIT 流水就复用；code_url 为空说明上次下单中途崩溃，继续补下单。
        Payment payment = findActiveInit(orderNo);
        if (payment == null) {
            payment = new Payment();
            payment.setPaymentNo(generatePaymentNo());
            payment.setOrderNo(orderNo);
            payment.setUserId(userId);
            payment.setAmount(order.getTotalAmount());
            payment.setChannel("WECHAT");
            payment.setStatus("INIT");
            payment.setTradeState("NOTPAY");
            payment.setRefundStatus("NONE");

            try {
                paymentMapper.insert(payment);
            } catch (DuplicateKeyException e) {
                payment = findActiveInit(orderNo);
                if (payment == null) {
                    throw new BusinessException(ResultCode.SYSTEM_ERROR, "支付单创建冲突，请重试");
                }
            }
        }
        if (payment.getCodeUrl() != null) {
            return toResponse(payment, order.getExpireAt());
        }
        // createdAt 非空说明这条 INIT 是从库里查出来的；10 秒内说明另一个请求
        // 刚插入、正在调微信下单，此时不能重复下单，否则会互相覆盖结果。
        if (payment.getCreatedAt() != null
                && payment.getCreatedAt().isAfter(LocalDateTime.now().minusSeconds(10))) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "支付单正在创建，请稍后重试");
        }

        try {
            LocalDateTime expireAt = order.getExpireAt() == null
                    ? LocalDateTime.now().plusMinutes(15) : order.getExpireAt();
            NativePrepayResponse wx = wechatPayClient.prepayNative(new NativePrepayRequest(
                    props.getAppId(), props.getMchId(), "电影票 " + orderNo,
                    payment.getPaymentNo(),
                    expireAt.withNano(0).atZone(ZONE).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                    props.getNotifyUrl(), com.ticketcloud.payment.wechat.WechatAmounts.toFen(payment.getAmount()),
                    orderNo));
            // 条件更新：不改 status，避免把并发回调已置为 SUCCESS 的流水覆盖回 INIT。
            Payment patch = new Payment();
            patch.setPrepayId(wx.getPrepayId());
            patch.setCodeUrl(wx.getCodeUrl());
            patch.setTradeState("NOTPAY");
            int updated = paymentMapper.update(patch, Wrappers.<Payment>lambdaUpdate()
                    .eq(Payment::getPaymentNo, payment.getPaymentNo())
                    .eq(Payment::getStatus, "INIT"));
            if (updated == 0) {
                Payment current = findByPaymentNo(payment.getPaymentNo());
                if (current != null && "SUCCESS".equals(current.getStatus())) {
                    throw new BusinessException(ResultCode.BAD_REQUEST, "订单已支付");
                }
                throw new BusinessException(ResultCode.BUSINESS_ERROR, "支付单状态已变更，请刷新后重试");
            }
            payment.setPrepayId(wx.getPrepayId());
            payment.setCodeUrl(wx.getCodeUrl());
            payment.setTradeState("NOTPAY");
            meterRegistry.counter("ticket.payment.prepay", "result", "success").increment();
            return toResponse(payment, order.getExpireAt());
        } catch (WechatPayException e) {
            markFailedIfInit(payment.getPaymentNo());
            meterRegistry.counter("ticket.payment.prepay", "result", "failed").increment();
            log.error("微信下单失败 orderNo={} paymentNo={}", orderNo, payment.getPaymentNo(), e);
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "支付下单失败，请稍后重试");
        } catch (RuntimeException e) {
            markFailedIfInit(payment.getPaymentNo());
            meterRegistry.counter("ticket.payment.prepay", "result", "failed").increment();
            log.error("支付下单异常 orderNo={} paymentNo={}", orderNo, payment.getPaymentNo(), e);
            throw e;
        }
    }

    /** 仅当流水仍为 INIT 时置为失败，避免覆盖并发回调写入的 SUCCESS。 */
    private void markFailedIfInit(String paymentNo) {
        Payment patch = new Payment();
        patch.setStatus("FAILED");
        patch.setTradeState("PAYERROR");
        paymentMapper.update(patch, Wrappers.<Payment>lambdaUpdate()
                .eq(Payment::getPaymentNo, paymentNo)
                .eq(Payment::getStatus, "INIT"));
    }

    public PaymentStatusResponse getPayment(Long userId, String paymentNo) {
        Payment payment = findByPaymentNo(paymentNo);
        if (payment == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "支付单不存在");
        }
        if (!payment.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看该支付单");
        }
        return new PaymentStatusResponse(payment.getPaymentNo(), payment.getOrderNo(),
                payment.getStatus(), payment.getTradeState(), payment.getPaidAt());
    }

    public Payment findByPaymentNo(String paymentNo) {
        return paymentMapper.selectOne(Wrappers.<Payment>lambdaQuery()
                .eq(Payment::getPaymentNo, paymentNo));
    }

    public Payment findActiveInit(String orderNo) {
        return paymentMapper.selectOne(Wrappers.<Payment>lambdaQuery()
                .eq(Payment::getOrderNo, orderNo)
                .eq(Payment::getStatus, "INIT")
                .orderByDesc(Payment::getId)
                .last("LIMIT 1"));
    }

    public List<Payment> findReconcileCandidates(int limit) {
        LocalDateTime now = LocalDateTime.now();
        return paymentMapper.selectList(Wrappers.<Payment>lambdaQuery()
                .eq(Payment::getStatus, "INIT")
                // Payment刚创建时，createdAt大于now minus reconcileDelaySeconds=30s
                // 等过了30s后 createdAt才小于now minus reconcileDelaySeconds
                // 还没过24小时的时候，createdAt必然大于now minus 24h
                // 所以这段代码的含义是,找出payment的创建时间处于30s后到24小时以内的payment
                .lt(Payment::getCreatedAt, now.minusSeconds(props.getReconcileDelaySeconds()))
                .gt(Payment::getCreatedAt, now.minusHours(24))
                .orderByAsc(Payment::getId)
                .last("LIMIT " + limit));
    }

    /**
     * 查出已置 SUCCESS 但事件尚未发出的流水（主动查单先置 SUCCESS 再发 Kafka，
     * Kafka 抖动会让流水停在 SUCCESS + event_published=0）。对账任务用它们补发事件。
     */
    public List<Payment> findUnpublishedSuccess(int limit) {
        LocalDateTime now = LocalDateTime.now();
        return paymentMapper.selectList(Wrappers.<Payment>lambdaQuery()
                .eq(Payment::getStatus, "SUCCESS")
                .eq(Payment::getEventPublished, false)
                .gt(Payment::getPaidAt, now.minusHours(24))
                .orderByAsc(Payment::getId)
                .last("LIMIT " + limit));
    }

    public void markClosed(String paymentNo, String tradeState) {
        Payment patch = new Payment();
        patch.setStatus("CLOSED");
        patch.setTradeState(tradeState == null ? "CLOSED" : tradeState);
        paymentMapper.update(patch, Wrappers.<Payment>lambdaUpdate()
                .eq(Payment::getPaymentNo, paymentNo)
                .eq(Payment::getStatus, "INIT"));
    }

    /** 退款成功：只推进退款状态，保留支付状态 SUCCESS 作为收款凭证。 */
    public void markRefundSucceeded(String paymentNo, String refundId,
                                    java.math.BigDecimal refundAmount, LocalDateTime refundedAt) {
        Payment patch = new Payment();
        patch.setRefundStatus("SUCCESS");
        patch.setRefundId(refundId);
        patch.setRefundAmount(refundAmount);
        patch.setRefundedAt(refundedAt);
        paymentMapper.update(patch, Wrappers.<Payment>lambdaUpdate()
                .eq(Payment::getPaymentNo, paymentNo)
                .eq(Payment::getRefundStatus, "REFUNDING"));
    }

    /** 退款失败：回到 FAILED，允许后续重试（out_refund_no 幂等）。 */
    public void markRefundFailed(String paymentNo) {
        Payment patch = new Payment();
        patch.setRefundStatus("FAILED");
        paymentMapper.update(patch, Wrappers.<Payment>lambdaUpdate()
                .eq(Payment::getPaymentNo, paymentNo)
                .eq(Payment::getRefundStatus, "REFUNDING"));
    }

    /** 退款处理中的流水，供主动查退款单收尾。 */
    public List<Payment> findRefunding(int limit) {
        LocalDateTime now = LocalDateTime.now();
        return paymentMapper.selectList(Wrappers.<Payment>lambdaQuery()
                .eq(Payment::getRefundStatus, "REFUNDING")
                .gt(Payment::getUpdatedAt, now.minusHours(24))
                .orderByAsc(Payment::getId)
                .last("LIMIT " + limit));
    }

    private PrepayResponse toResponse(Payment payment, LocalDateTime orderExpireAt) {
        LocalDateTime expiresAt = orderExpireAt;
        if (expiresAt == null) {
            LocalDateTime createdAt = payment.getCreatedAt() == null
                    ? LocalDateTime.now() : payment.getCreatedAt();
            expiresAt = createdAt.plusMinutes(props.getPrepayReuseMinutes());
        }
        return new PrepayResponse(payment.getPaymentNo(), payment.getCodeUrl(),
                expiresAt, props.isMock());
    }

    private String generatePaymentNo() {
        // 数字字面量的下划线分隔符，Java 7 起支持，等价于 1000000，纯粹为了好读
        // new Random() 或 Math.random() 内部是一个共享的 AtomicLong seed，
        // 每次 nextInt 都要 CAS 抢更新 —— 高并发下这是个热点。ThreadLocalRandom 每个线程持有自己的种子，无竞争，
        // 并且刻意做了 seed 扰动，避免多线程拿到高度相关的序列。
        return "PAY" + LocalDateTime.now().format(NO_FMT)
                + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }
}
