package com.ticketcloud.payment.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.dto.wechat.RefundRequest;
import com.ticketcloud.payment.dto.wechat.RefundResponse;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.ticketcloud.payment.wechat.WechatAmounts;
import com.ticketcloud.payment.wechat.WechatPayClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 微信全额退款。
 *
 * 触发场景只有一个：钱已经在微信侧收妥，但本地订单无法结算（订单已取消/不存在）。
 * 正常订单不会走到这里 —— 已支付订单不允许取消，所以没有「用户主动退款」入口。
 *
 * 幂等分两层：
 * - out_refund_no 由 paymentNo 派生，微信侧同一退款单号不会重复退钱；
 * - refund_status 条件更新保证并发调用只有一个真正发起请求。
 *
 * 状态机：NONE/FAILED → REFUNDING → SUCCESS（或回到 FAILED 重试）。
 * 微信同步返回 PROCESSING 时保持 REFUNDING，由 PaymentReconcileJob 主动查退款单收尾。
 */
@Service
public class PaymentRefundService {

    private static final Logger log = LoggerFactory.getLogger(PaymentRefundService.class);
    private static final Set<String> TERMINAL_FAILURES = Set.of("CLOSED", "ABNORMAL");

    private final PaymentService paymentService;
    private final PaymentMapper paymentMapper;
    private final WechatPayClient wechatPayClient;
    private final MeterRegistry meterRegistry;

    public PaymentRefundService(PaymentService paymentService,
                                PaymentMapper paymentMapper,
                                WechatPayClient wechatPayClient,
                                MeterRegistry meterRegistry) {
        this.paymentService = paymentService;
        this.paymentMapper = paymentMapper;
        this.wechatPayClient = wechatPayClient;
        this.meterRegistry = meterRegistry;
    }

    /**
     * 申请全额退款。重复调用安全：已成功/处理中直接返回。
     *
     * @throws BusinessException 支付未成功、状态异常或微信受理失败。调用方应重试。
     */
    public void refund(String paymentNo, String reason) {
        Payment payment = paymentService.findByPaymentNo(paymentNo);
        if (payment == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "支付单不存在");
        }
        if ("SUCCESS".equals(payment.getRefundStatus())) {
            return;
        }
        if (!"SUCCESS".equals(payment.getStatus())) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "支付未成功，不能退款");
        }
        if ("REFUNDING".equals(payment.getRefundStatus())) {
            // 另一个线程已经受理，等查单任务收尾
            return;
        }

        Payment patch = new Payment();
        patch.setRefundStatus("REFUNDING");
        patch.setRefundReason(reason);
        int rows = paymentMapper.update(patch, Wrappers.<Payment>lambdaUpdate()
                .eq(Payment::getPaymentNo, paymentNo)
                .and(w -> w.isNull(Payment::getRefundStatus)
                        .or().eq(Payment::getRefundStatus, "NONE")
                        .or().eq(Payment::getRefundStatus, "FAILED")));
        if (rows == 0) {
            // 并发下别人先抢到了：按已受理处理，不重复发起
            Payment current = paymentService.findByPaymentNo(paymentNo);
            if (current != null && ("SUCCESS".equals(current.getRefundStatus())
                    || "REFUNDING".equals(current.getRefundStatus()))) {
                return;
            }
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "退款状态异常，请重试");
        }

        int fen = WechatAmounts.toFen(payment.getAmount());
        try {
            RefundResponse response = wechatPayClient.refund(new RefundRequest(
                    paymentNo, outRefundNo(paymentNo), reason, fen, fen));
            applyResponse(payment, response);
        } catch (RuntimeException e) {
            // 网络异常/微信拒绝：回到 FAILED，让消息重投时能再次抢占并发起（幂等键保证不重复退）
            paymentService.markRefundFailed(paymentNo);
            meterRegistry.counter("ticket.payment.refund", "result", "failed").increment();
            log.error("微信退款失败 paymentNo={} reason={}", paymentNo, reason, e);
            throw e;
        }
    }

    /** 主动查退款单：收尾同步响应为 PROCESSING 的退款。 */
    public void reconcileRefunding(int limit) {
        List<Payment> candidates = paymentService.findRefunding(limit);
        for (Payment payment : candidates) {
            try {
                RefundResponse response =
                        wechatPayClient.queryRefund(outRefundNo(payment.getPaymentNo()));
                applyResponse(payment, response);
            } catch (Exception e) {
                log.warn("查询退款单失败 paymentNo={}", payment.getPaymentNo(), e);
                meterRegistry.counter("ticket.payment.refund", "result", "query_error").increment();
            }
        }
    }

    private void applyResponse(Payment payment, RefundResponse response) {
        String status = response == null ? null : response.getStatus();
        if ("SUCCESS".equals(status)) {
            paymentService.markRefundSucceeded(payment.getPaymentNo(),
                    response.getRefundId(), payment.getAmount(), LocalDateTime.now());
            meterRegistry.counter("ticket.payment.refund", "result", "success").increment();
            log.info("微信退款成功 paymentNo={} refundId={}",
                    payment.getPaymentNo(), response.getRefundId());
            return;
        }
        if (TERMINAL_FAILURES.contains(status)) {
            paymentService.markRefundFailed(payment.getPaymentNo());
            meterRegistry.counter("ticket.payment.refund", "result", "closed").increment();
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "微信退款失败，状态 " + status + "，需要人工处理");
        }
        // PROCESSING：保持 REFUNDING，等下一轮查询
        meterRegistry.counter("ticket.payment.refund", "result", "processing").increment();
        log.info("微信退款处理中 paymentNo={}", payment.getPaymentNo());
    }

    /** 退款单号由 paymentNo 派生，天然幂等；长度远小于微信 64 字符上限。 */
    public static String outRefundNo(String paymentNo) {
        return "RF" + paymentNo;
    }
}
