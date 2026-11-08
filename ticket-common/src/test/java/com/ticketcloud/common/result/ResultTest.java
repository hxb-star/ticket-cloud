package com.ticketcloud.common.result;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResultTest {

    @Test
    void success_carries_data_and_code_200() {
        Result<String> r = Result.success("hello");
        assertEquals(200, r.getCode());
        assertEquals("hello", r.getData());
        assertTrue(r.isSuccess());
    }

    @Test
    void success_without_data_still_code_200() {
        Result<Void> r = Result.success();
        assertEquals(200, r.getCode());
        assertNull(r.getData());
    }

    @Test
    void error_uses_enum_code_and_message() {
        Result<Void> r = Result.error(ResultCode.INSUFFICIENT_BALANCE);
        assertEquals(400, r.getCode());
        assertEquals("余额不足", r.getMessage());
        assertFalse(r.isSuccess());
    }

    @Test
    void error_with_custom_message_overrides_enum_message() {
        Result<Void> r = Result.error(ResultCode.INSUFFICIENT_BALANCE, "余额还差 30 元");
        assertEquals(400, r.getCode());
        assertEquals("余额还差 30 元", r.getMessage());
    }

    @Test
    void business_exception_is_not_a_success_code() {
        assertNotEquals(ResultCode.BUSINESS_ERROR.getCode(), ResultCode.SUCCESS.getCode());
    }
}
