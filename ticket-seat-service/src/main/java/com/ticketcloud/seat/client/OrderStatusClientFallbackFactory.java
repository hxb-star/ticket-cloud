package com.ticketcloud.seat.client;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * order-service 不可用时的兜底。
 *
 * 返回错误 Result 而不是抛异常：回收任务是兜底设施，不能因为一次查询失败
 * 就把后续扫描周期一起带崩。调用方看到 !isSuccess() 会跳过本轮，下一轮重试。
 *
 * 启用它需要 `feign.sentinel.enabled=true`（见 application.yml）。
 */
@Component
public class OrderStatusClientFallbackFactory implements FallbackFactory<OrderStatusClient> {

    private static final Logger log = LoggerFactory.getLogger(OrderStatusClientFallbackFactory.class);

    private final MeterRegistry meterRegistry;

    public OrderStatusClientFallbackFactory(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public OrderStatusClient create(Throwable cause) {
        return body -> {
            meterRegistry.counter("ticket.client.fallback",
                    "client", "order", "method", "statuses").increment();
            log.error("order 服务调用失败 method=statuses body={}，座位回收本轮跳过",
                    body, cause);
            return Result.error(ResultCode.SERVICE_UNAVAILABLE, "order 服务暂时不可用");
        };
    }
}
