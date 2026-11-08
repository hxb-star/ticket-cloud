package com.ticketcloud.common.trace;

import com.ticketcloud.common.exception.GlobalExceptionHandler;
import com.ticketcloud.common.result.Result;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 验证 ResponseBodyAdvice 在真实的 MVC 处理链里生效 ——
 * 包括 @ExceptionHandler 返回的错误响应，而不只是直接调用 beforeBodyWrite。
 */
class TraceIdResponseAdviceMvcTest {

    private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new DemoController())
                .setControllerAdvice(new GlobalExceptionHandler(), new TraceIdResponseAdvice())
                .build();
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void success_response_carries_trace_id() throws Exception {
        MDC.put("traceId", TRACE);

        mvc.perform(get("/ok"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.traceId").value(TRACE));
    }

    @Test
    void unhandled_exception_response_carries_trace_id() throws Exception {
        MDC.put("traceId", TRACE);

        mvc.perform(get("/boom"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.traceId").value(TRACE));
    }

    @RestController
    static class DemoController {

        @GetMapping("/ok")
        Result<String> ok() {
            return Result.success("ok");
        }

        @GetMapping("/boom")
        Result<String> boom() {
            throw new IllegalStateException("boom");
        }
    }
}
