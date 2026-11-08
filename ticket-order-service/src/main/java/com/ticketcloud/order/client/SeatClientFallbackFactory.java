package com.ticketcloud.order.client;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * seat 服务被熔断或不可达时的兜底。
 *
 * 实现 FallbackFactory 而不是直接给 @FeignClient(fallback = ...) 用：
 * 只有 factory 能拿到触发兜底的 Throwable，从而区分超时 / 连接失败 / 下游 5xx / Sentinel 熔断，
 * 并把原因落到日志和指标上；fallback 形式会把异常完全吞掉，线上无从排障。
 *
 * 必须是一个 Spring bean（@Component）。
 * 启用它需要 `feign.sentinel.enabled=true`（注意不是 spring.cloud.openfeign.*）。
 */
@Component
public class SeatClientFallbackFactory implements FallbackFactory<SeatClient> {

    private static final Logger log = LoggerFactory.getLogger(SeatClientFallbackFactory.class);
    private static final String CLIENT = "seat";

    private final MeterRegistry meterRegistry;

    public SeatClientFallbackFactory(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public SeatClient create(Throwable cause) {
        String reason = FallbackSupport.classify(cause);

        return new SeatClient() {

            @Override
            public Result<Void> lock(Map<String, Object> body) {
                FallbackSupport.record(meterRegistry, CLIENT, "lock", reason);
                // lock 失败必须让下单失败：返回错误码，由调用方的 ResultChecks 抛异常回滚全局事务
                log.warn("seat 服务调用失败 method=lock body={} reason={}，下单将失败并回滚",
                        body, reason, cause);
                return Result.error(ResultCode.SERVICE_UNAVAILABLE, "座位服务暂时不可用，请稍后重试");
            }

            @Override
            public Result<Void> release(Map<String, Object> body) {
                FallbackSupport.record(meterRegistry, CLIENT, "release", reason);
                // 释放失败不能抛异常，否则会把取消订单的流程也带崩（Sentinel 还会把异常包成 AssertionError）；
                // 但必须留下 error 日志和指标 —— 座位最终由 seat-service 的回收任务兜底
                log.error("seat 服务调用失败 method=release body={} reason={}，座位释放失败，将由座位回收任务兜底",
                        body, reason, cause);
                return Result.error(ResultCode.SERVICE_UNAVAILABLE, "座位服务暂时不可用，座位将在超时后自动释放");
            }
        };
    }
}
