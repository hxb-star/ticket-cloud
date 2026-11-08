package com.ticketcloud.common.trace;

import com.ticketcloud.common.result.Result;
import org.slf4j.MDC;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * 给所有 {@link Result} 响应补上 traceId。
 *
 * 只在 Servlet 栈的服务中生效；ticket-gateway 是 WebFlux 栈且不扫描
 * com.ticketcloud，网关的 traceId 由自己的响应头过滤器提供。
 *
 * 为什么不在 GlobalExceptionHandler 里设置：成功响应也需要 traceId。
 * 用户下单报错时往往只截了一张「系统繁忙」的图，没有 traceId 就只能靠
 * 时间 + userId 去日志里猜；有 traceId 可以直接打开 Zipkin。
 */
@ControllerAdvice
public class TraceIdResponseAdvice implements ResponseBodyAdvice<Object> {

    private static final String MDC_TRACE_ID = "traceId";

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
        if (body instanceof Result<?> result && result.getTraceId() == null) {
            result.setTraceId(MDC.get(MDC_TRACE_ID));
        }
        return body;
    }
}
