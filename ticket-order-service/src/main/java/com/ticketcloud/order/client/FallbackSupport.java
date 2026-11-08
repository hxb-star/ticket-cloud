package com.ticketcloud.order.client;

import com.alibaba.csp.sentinel.slots.block.BlockException;
import feign.FeignException;
import io.micrometer.core.instrument.MeterRegistry;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;

/**
 * 三个 Feign 兜底工厂共用的逻辑：异常归类和指标埋点。
 *
 * 指标和标签都保持低基数：client 只有三个服务，method 是接口方法名，reason 是有限的几类。
 */
final class FallbackSupport {

    private FallbackSupport() {
    }

    static void record(MeterRegistry registry, String client, String method, String reason) {
        // Prometheus 里会变成 ticket_client_fallback_total{client,method,reason}
        registry.counter("ticket.client.fallback",
                "client", client, "method", method, "reason", reason).increment();
    }

    /**
     * 把触发异常归类成稳定的低基数标签。
     *
     * 注意顺序：RetryableException 是 FeignException 的子类，超时/连接失败要先看 cause 链，
     * 否则会被误标成 http_-1。
     */
    static String classify(Throwable cause) {
        if (cause instanceof BlockException block) {
            return "blocked_" + block.getClass().getSimpleName();
        }
        if (hasCause(cause, SocketTimeoutException.class)) {
            return "timeout";
        }
        if (hasCause(cause, ConnectException.class)) {
            return "connect_refused";
        }
        if (cause instanceof FeignException feign) {
            return "http_" + feign.status();
        }
        if (hasCause(cause, IOException.class)) {
            return "io";
        }
        return cause.getClass().getSimpleName();
    }

    private static boolean hasCause(Throwable cause, Class<? extends Throwable> type) {
        for (Throwable t = cause; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }
}
