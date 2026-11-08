package com.ticketcloud.gateway.filter;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 把当前 span 的 traceId 写到响应头，网关自己产生的错误（401/429/503）也能被追溯。
 *
 * 下游服务的错误响应体里已经带 traceId（ticket-common 的 TraceIdResponseAdvice），
 * 但网关在转发之前就短路掉的请求到不了下游，所以这一层必须单独做。
 *
 * order 必须小于 JwtAuthFilter 的 -100：鉴权失败时写响应的是 UnauthorizedWriter，
 * 头要在它之前放进 exchange，否则 401 响应没有 traceId。
 */
@Component
public class TraceIdResponseFilter implements GlobalFilter, Ordered {

    public static final String TRACE_HEADER = "X-Trace-Id";

    private final Tracer tracer;

    public TraceIdResponseFilter(Tracer tracer) {
        this.tracer = tracer;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Span span = tracer.currentSpan();
        if (span != null) {
            exchange.getResponse().getHeaders().set(TRACE_HEADER, span.context().traceId());
        }
        return chain.filter(exchange);
    }

    @Override
    public int getOrder() {
        return -200;
    }
}
