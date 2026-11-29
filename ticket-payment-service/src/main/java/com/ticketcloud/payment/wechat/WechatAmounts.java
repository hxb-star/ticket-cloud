package com.ticketcloud.payment.wechat;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;

import java.math.BigDecimal;

public final class WechatAmounts {

    private WechatAmounts() {}

    /** 元转分；微信只接受整数分，超过两位小数直接拒绝。 */
    public static int toFen(BigDecimal amount) {
        if (amount == null || amount.signum() < 0) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "支付金额非法");
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "支付金额最多两位小数");
        }
        try {
            return amount.movePointRight(2).intValueExact();
        } catch (ArithmeticException e) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "支付金额超出范围");
        }
    }
}
