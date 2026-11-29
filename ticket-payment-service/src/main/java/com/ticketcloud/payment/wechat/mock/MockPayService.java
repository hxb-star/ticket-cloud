package com.ticketcloud.payment.wechat.mock;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.dto.wechat.WechatTransaction;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.service.PaymentService;
import com.ticketcloud.payment.wechat.WechatAmounts;
import com.ticketcloud.payment.wechat.WechatPayProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

@Service
@ConditionalOnProperty(name = "ticket.wechatpay.mode", havingValue = "mock")
public class MockPayService {

    private final PaymentService paymentService;
    private final MockWechatPayNotifier notifier;
    private final WechatPayProperties props;

    public MockPayService(PaymentService paymentService,
                          MockWechatPayNotifier notifier,
                          WechatPayProperties props) {
        this.paymentService = paymentService;
        this.notifier = notifier;
        this.props = props;
    }

    public void simulate(Long userId, String paymentNo) {
        Payment payment = paymentService.findByPaymentNo(paymentNo);
        if (payment == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "支付单不存在");
        }
        if (!payment.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作该支付单");
        }
        if (!"INIT".equals(payment.getStatus())) {
            throw new BusinessException(ResultCode.BAD_REQUEST,
                    "支付单状态不是 INIT，当前为 " + payment.getStatus());
        }

        WechatTransaction tx = new WechatTransaction();
        tx.setAppid(props.getAppId());
        tx.setMchid(props.getMchId());
        tx.setOutTradeNo(payment.getPaymentNo());
        tx.setTransactionId("MOCKTX" + payment.getPaymentNo());
        tx.setTradeType("NATIVE");
        tx.setTradeState("SUCCESS");
        tx.setSuccessTime(LocalDateTime.now().withNano(0)
                .atZone(ZoneId.of("Asia/Shanghai"))
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        tx.setAmount(new WechatTransaction.Amount(
                WechatAmounts.toFen(payment.getAmount()), "CNY"));
        tx.setPayer(new WechatTransaction.Payer("mock-openid"));

        notifier.notify(tx);
    }
}
