package com.ticketcloud.common.metrics;

import com.ticketcloud.common.result.Result;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * 把每个 {@link Result} 响应的业务 code 落成指标：ticket_response_code_total{application, code}。
 *
 * 为什么需要它：本项目的业务错误（BusinessException、Feign fallback）HTTP 状态
 * 仍然是 200，Micrometer 的 http_server_requests 只按 HTTP status 打标签，
 * Grafana 的 5xx 面板看不到下单失败。这个指标直接统计响应体里的 code，
 * 混沌演练、库存不足、熔断降级都能在面板上看到。
 *
 * 只在 Servlet 栈的服务中生效；ticket-gateway 是 WebFlux 栈且不扫描
 * com.ticketcloud，网关的错误由自己的指标覆盖。
 */
@ControllerAdvice
public class ResultMetricsAdvice implements ResponseBodyAdvice<Object> {

    private final MeterRegistry meterRegistry;

    public ResultMetricsAdvice(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return Result.class.isAssignableFrom(returnType.getParameterType());
    }

    @Override
    public Object beforeBodyWrite(Object body,
                                  MethodParameter returnType,
                                  MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request,
                                  ServerHttpResponse response) {
        if (body instanceof Result<?> result) {
            // code 只有 200/400/401/403/404/409/500/503 几种，基数可控。
            // application 标签由各服务 yml 里的 management.metrics.tags 统一补上。
            meterRegistry.counter("ticket.response.code",
                    "code", String.valueOf(result.getCode())).increment();
        }
        return body;
    }
}
