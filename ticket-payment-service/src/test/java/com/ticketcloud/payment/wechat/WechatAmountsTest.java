package com.ticketcloud.payment.wechat;

import com.ticketcloud.common.exception.BusinessException;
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
    void rejects_more_than_two_decimals() {
        assertThrows(BusinessException.class,
                () -> WechatAmounts.toFen(new BigDecimal("1.005")));
    }

    @Test
    void rejects_null_and_negative() {
        assertThrows(BusinessException.class, () -> WechatAmounts.toFen(null));
        assertThrows(BusinessException.class,
                () -> WechatAmounts.toFen(new BigDecimal("-1.00")));
    }
}
