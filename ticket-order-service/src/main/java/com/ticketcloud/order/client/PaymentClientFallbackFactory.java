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
 * payment 服务被熔断或不可达时的兜底。
 *
 * 退款失败不能静默 ack：钱还在微信侧，订单已取消，必须让 Kafka 重试到退款成功，
 * 重试耗尽后进 DLT 人工处理。
 */
@Component
public class PaymentClientFallbackFactory implements FallbackFactory<PaymentClient> {

    private static final Logger log = LoggerFactory.getLogger(PaymentClientFallbackFactory.class);
    private static final String CLIENT = "payment";

    private final MeterRegistry meterRegistry;

    public PaymentClientFallbackFactory(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public PaymentClient create(Throwable cause) {
        String reason = FallbackSupport.classify(cause);
        return new PaymentClient() {
            @Override
            public Result<Void> refund(Map<String, Object> body) {
                FallbackSupport.record(meterRegistry, CLIENT, "refund", reason);
                log.error("payment 服务调用失败 method=refund body={} reason={}，退款未完成，等待重试",
                        body, reason, cause);
                return Result.error(ResultCode.SERVICE_UNAVAILABLE, "支付服务暂时不可用，退款未完成");
            }
        };
    }
}
