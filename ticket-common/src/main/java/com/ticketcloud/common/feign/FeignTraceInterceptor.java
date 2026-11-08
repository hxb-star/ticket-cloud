package com.ticketcloud.common.feign;

import com.ticketcloud.common.context.UserContext;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 把当前请求的身份与链路信息透传给下游服务。
 *
 * 没有它，userId 会在第一次 Feign 调用处丢掉，下游一律返回 401 ——
 * 这是网关模式下最容易踩的一脚，而且报错指向的是下游服务，很容易查错方向。
 */
public class FeignTraceInterceptor implements RequestInterceptor {

    private static final String MDC_TRACE_ID = "traceId";
    private static final String TRACE_HEADER = "X-Trace-Id";

    @Override
    public void apply(RequestTemplate template) {
        ServletRequestAttributes attrs =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs != null) {
            HttpServletRequest request = attrs.getRequest();
            String userId = request.getHeader(UserContext.USER_ID_HEADER);
            if (userId != null && !userId.isBlank()) {
                template.header(UserContext.USER_ID_HEADER, userId);
            }
        }

        // traceId 由 Micrometer Tracing 写入 MDC。
        // 没接入链路追踪时 MDC 里没有这个键，这里会是 null，跳过即可。
        // 注意：跨线程（异步、线程池）时 MDC 不会自动传递，那种场景要显式传递。
        String traceId = MDC.get(MDC_TRACE_ID);
        if (traceId != null && !traceId.isBlank()) {
            template.header(TRACE_HEADER, traceId);
        }
    }
}
