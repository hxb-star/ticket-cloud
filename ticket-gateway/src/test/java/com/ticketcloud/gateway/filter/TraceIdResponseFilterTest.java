package com.ticketcloud.gateway.filter;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TraceIdResponseFilterTest {

    private Tracer tracer;
    private GatewayFilterChain chain;

    @BeforeEach
    void setUp() {
        tracer = mock(Tracer.class);
        chain = mock(GatewayFilterChain.class);
        when(chain.filter(any())).thenReturn(Mono.empty());
    }

    @Test
    void writes_trace_id_header_from_current_span() {
        Span span = mock(Span.class);
        TraceContext context = mock(TraceContext.class);
        when(tracer.currentSpan()).thenReturn(span);
        when(span.context()).thenReturn(context);
        when(context.traceId()).thenReturn("4bf92f3577b34da6a3ce929d0e0e4736");

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/order").build());

        new TraceIdResponseFilter(tracer).filter(exchange, chain).block();

        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736",
                exchange.getResponse().getHeaders().getFirst(TraceIdResponseFilter.TRACE_HEADER));
        verify(chain).filter(exchange);
    }

    @Test
    void omits_header_when_no_span_and_still_forwards() {
        when(tracer.currentSpan()).thenReturn(null);

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/order").build());

        new TraceIdResponseFilter(tracer).filter(exchange, chain).block();

        assertNull(exchange.getResponse().getHeaders().getFirst(TraceIdResponseFilter.TRACE_HEADER));
        verify(chain).filter(exchange);
    }

    @Test
    void runs_before_auth_filter_so_401_also_carries_trace_id() {
        com.ticketcloud.gateway.config.JwtProperties props =
                new com.ticketcloud.gateway.config.JwtProperties();
        props.setSecret("ticket-cloud-local-dev-secret-key-please-change-in-production");
        JwtAuthFilter authFilter = new JwtAuthFilter(
                props, new com.ticketcloud.gateway.support.UnauthorizedWriter());

        assertTrue(new TraceIdResponseFilter(tracer).getOrder() < authFilter.getOrder());
    }
}
