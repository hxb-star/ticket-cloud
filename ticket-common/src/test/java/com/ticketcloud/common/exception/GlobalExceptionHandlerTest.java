package com.ticketcloud.common.exception;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void business_exception_maps_to_its_own_code_and_message() {
        Result<Void> r = handler.handleBusiness(new BusinessException(ResultCode.SEAT_OCCUPIED));
        assertEquals(409, r.getCode());
        assertEquals("座位已被占用", r.getMessage());
    }

    @Test
    void business_exception_with_custom_message() {
        Result<Void> r = handler.handleBusiness(new BusinessException(ResultCode.BAD_REQUEST, "座位号超出范围"));
        assertEquals(400, r.getCode());
        assertEquals("座位号超出范围", r.getMessage());
    }

    @Test
    void unknown_exception_degrades_to_system_error_without_leaking_detail() {
        Result<Void> r = handler.handleUnknown(new RuntimeException("数据库连接串泄露风险"));
        assertEquals(500, r.getCode());
        // 内部细节绝不能回传给调用方
        assertFalse(r.getMessage().contains("数据库连接串"));
        assertEquals(ResultCode.SYSTEM_ERROR.getMessage(), r.getMessage());
    }
}
