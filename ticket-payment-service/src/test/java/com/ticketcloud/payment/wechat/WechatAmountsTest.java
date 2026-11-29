package com.ticketcloud.payment.wechat;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class WechatAmountsTest {

    @Test
    void converts_yuan_to_fen() {
        assertEquals(9000, WechatAmounts.toFen(new BigDecimal("90.00")));
        assertEquals(1, WechatAmounts.toFen(new BigDecimal("0.01")));
        assertEquals(100, WechatAmounts.toFen(new BigDecimal("1")));
    }

    @Test
    void accepts_trailing_zeros_beyond_two_decimals() {
        assertEquals(9000, WechatAmounts.toFen(new BigDecimal("90.000")));
        assertEquals(123, WechatAmounts.toFen(new BigDecimal("1.230")));
    }

    @Test
    void rejects_more_than_two_decimals() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> WechatAmounts.toFen(new BigDecimal("1.005")));
        assertEquals(ResultCode.BAD_REQUEST, ex.getResultCode());
        assertTrue(ex.getMessage().contains("最多两位小数"));
    }

    @Test
    void rejects_null_and_negative() {
        BusinessException nullEx = assertThrows(BusinessException.class,
                () -> WechatAmounts.toFen(null));
        assertEquals(ResultCode.BAD_REQUEST, nullEx.getResultCode());
        assertTrue(nullEx.getMessage().contains("非法"));

        BusinessException negativeEx = assertThrows(BusinessException.class,
                () -> WechatAmounts.toFen(new BigDecimal("-1.00")));
        assertEquals(ResultCode.BAD_REQUEST, negativeEx.getResultCode());
        assertTrue(negativeEx.getMessage().contains("非法"));
    }

    @Test
    void accepts_int_max_fen() {
        assertEquals(Integer.MAX_VALUE, WechatAmounts.toFen(new BigDecimal("21474836.47")));
    }

    @Test
    void rejects_int_overflow() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> WechatAmounts.toFen(new BigDecimal("21474836.48")));
        assertEquals(ResultCode.BAD_REQUEST, ex.getResultCode());
        assertTrue(ex.getMessage().contains("超出范围"));
    }
}
