package com.ticketcloud.order.client;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

/**
 * movie 服务被熔断或不可达时的兜底。
 *
 * 查不到场次就没法确定票价，只能让下单失败 —— 返回 503，
 * 由 OrderService 里的 ResultChecks.value 抛异常回滚全局事务。
 *
 * 启用它需要 `feign.sentinel.enabled=true`。
 */
@Component
public class MovieClientFallbackFactory implements FallbackFactory<MovieClient> {

    private static final Logger log = LoggerFactory.getLogger(MovieClientFallbackFactory.class);
    private static final String CLIENT = "movie";

    private final MeterRegistry meterRegistry;

    public MovieClientFallbackFactory(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public MovieClient create(Throwable cause) {
        String reason = FallbackSupport.classify(cause);

        return scheduleId -> {
            FallbackSupport.record(meterRegistry, CLIENT, "getSchedule", reason);
            log.warn("movie 服务调用失败 method=getSchedule scheduleId={} reason={}，下单将失败",
                    scheduleId, reason, cause);
            return Result.error(ResultCode.SERVICE_UNAVAILABLE, "场次服务暂时不可用，请稍后重试");
        };
    }
}
