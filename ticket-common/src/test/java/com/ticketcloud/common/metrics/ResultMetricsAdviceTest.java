package com.ticketcloud.common.metrics;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;

import static org.junit.jupiter.api.Assertions.*;

class ResultMetricsAdviceTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ResultMetricsAdvice advice = new ResultMetricsAdvice(registry);

    @Test
    void counts_error_code() {
        advice.beforeBodyWrite(Result.error(ResultCode.SYSTEM_ERROR), null, null, null, null, null);

        assertEquals(1.0, registry.get("ticket.response.code")
                .tag("code", "500").counter().count());
    }

    @Test
    void counts_success_and_failure_separately() {
        advice.beforeBodyWrite(Result.success("ok"), null, null, null, null, null);
        advice.beforeBodyWrite(Result.error(ResultCode.SERVICE_UNAVAILABLE), null, null, null, null, null);
        advice.beforeBodyWrite(Result.error(ResultCode.SERVICE_UNAVAILABLE), null, null, null, null, null);

        assertEquals(1.0, registry.get("ticket.response.code")
                .tag("code", "200").counter().count());
        assertEquals(2.0, registry.get("ticket.response.code")
                .tag("code", "503").counter().count());
    }

    @Test
    void ignores_non_result_body() {
        advice.beforeBodyWrite("plain", null, null, null, null, null);

        assertTrue(registry.getMeters().isEmpty());
    }

    @Test
    void supports_result_return_types() throws NoSuchMethodException {
        MethodParameter resultParam = new MethodParameter(
                ResultMetricsAdviceTest.class.getDeclaredMethod("resultHandler"), -1);
        MethodParameter stringParam = new MethodParameter(
                ResultMetricsAdviceTest.class.getDeclaredMethod("stringHandler"), -1);

        assertTrue(advice.supports(resultParam, null));
        assertFalse(advice.supports(stringParam, null));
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
