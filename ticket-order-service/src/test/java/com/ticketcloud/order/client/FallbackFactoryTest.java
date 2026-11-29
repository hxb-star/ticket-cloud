package com.ticketcloud.order.client;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FallbackFactoryTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void seat_lock_returns_service_unavailable_and_records_metric() {
        SeatClient client = new SeatClientFallbackFactory(registry)
                .create(new SocketTimeoutException("timeout"));

        Result<Void> result = client.lock(Map.of());

        assertEquals(ResultCode.SERVICE_UNAVAILABLE.getCode(), result.getCode());
        assertEquals(1.0, registry.get("ticket.client.fallback")
                .tags("client", "seat", "method", "lock", "reason", "timeout")
                .counter().count());
    }

    @Test
    void movie_get_schedule_returns_service_unavailable() {
        MovieClient client = new MovieClientFallbackFactory(registry)
                .create(new SocketTimeoutException("timeout"));

        var result = client.getSchedule(1L);

        assertEquals(ResultCode.SERVICE_UNAVAILABLE.getCode(), result.getCode());
    }

    @Test
    void account_deduct_returns_service_unavailable_so_consumer_can_fail_fast() {
        AccountClient client = new AccountClientFallbackFactory(registry)
                .create(new SocketTimeoutException("timeout"));

        Result<Void> result = client.deduct(Map.of("userId", 1L, "amount", 100));

        assertFalse(result.isSuccess());
        assertEquals(ResultCode.SERVICE_UNAVAILABLE.getCode(), result.getCode());
    }

    @Test
    void payment_refund_returns_service_unavailable_so_consumer_can_retry() {
        PaymentClient client = new PaymentClientFallbackFactory(registry)
                .create(new SocketTimeoutException("timeout"));

        Result<Void> result = client.refund(Map.of("paymentNo", "P-1"));

        assertFalse(result.isSuccess());
        assertEquals(ResultCode.SERVICE_UNAVAILABLE.getCode(), result.getCode());
    }

    @Test
    void classify_traverses_cause_chain() {
        assertEquals("timeout",
                FallbackSupport.classify(new RuntimeException(new SocketTimeoutException())));
        assertEquals("connect_refused",
                FallbackSupport.classify(new RuntimeException(new ConnectException())));
        assertEquals("IllegalArgumentException",
                FallbackSupport.classify(new IllegalArgumentException()));
    }
}
