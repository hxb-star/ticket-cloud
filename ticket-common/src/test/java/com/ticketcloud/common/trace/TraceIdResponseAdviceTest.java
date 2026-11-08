package com.ticketcloud.common.trace;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.core.MethodParameter;

import static org.junit.jupiter.api.Assertions.*;

class TraceIdResponseAdviceTest {

    private final TraceIdResponseAdvice advice = new TraceIdResponseAdvice();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void fills_trace_id_from_mdc() {
        MDC.put("traceId", "4bf92f3577b34da6a3ce929d0e0e4736");

        Result<Void> body = Result.error(ResultCode.SYSTEM_ERROR);
        Object returned = advice.beforeBodyWrite(body, null, null, null, null, null);

        assertSame(body, returned);
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", body.getTraceId());
    }

    @Test
    void leaves_trace_id_null_when_no_active_trace() {
        Result<Void> body = Result.error(ResultCode.SYSTEM_ERROR);

        advice.beforeBodyWrite(body, null, null, null, null, null);

        assertNull(body.getTraceId());
    }

    @Test
    void does_not_overwrite_existing_trace_id() {
        MDC.put("traceId", "from-mdc");
        Result<Void> body = Result.error(ResultCode.SYSTEM_ERROR);
        body.setTraceId("explicit");

        advice.beforeBodyWrite(body, null, null, null, null, null);

        assertEquals("explicit", body.getTraceId());
    }

    @Test
    void supports_result_return_types() throws NoSuchMethodException {
        MethodParameter resultParam = new MethodParameter(
                TraceIdResponseAdviceTest.class.getDeclaredMethod("resultHandler"), -1);
        MethodParameter stringParam = new MethodParameter(
                TraceIdResponseAdviceTest.class.getDeclaredMethod("stringHandler"), -1);

        assertTrue(advice.supports(resultParam, null));
        assertFalse(advice.supports(stringParam, null));
    }

    @Test
    void passes_non_result_body_through_untouched() {
        assertSame("plain", advice.beforeBodyWrite("plain", null, null, null, null, null));
    }

    @SuppressWarnings("unused")
    private static Result<Void> resultHandler() {
        return Result.success();
    }

    @SuppressWarnings("unused")
    private static String stringHandler() {
        return "";
    }
}
