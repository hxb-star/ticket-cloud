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
 * account 服务被熔断或不可达时的兜底。
 *
 * 三个方法的语义不同，兜底后的处理也不同：
 * - freeze：下单流程里的一步，失败必须让下单失败并回滚全局事务；
 * - deduct：支付已经成功，扣款失败必须让 Kafka 消费者抛异常重试，不能悄悄 ack；
 * - unfreeze：取消订单的补偿动作，失败后由 order_compensation 任务自动重试。
 *
 * 启用它需要 `feign.sentinel.enabled=true`。
 */
@Component
public class AccountClientFallbackFactory implements FallbackFactory<AccountClient> {

    private static final Logger log = LoggerFactory.getLogger(AccountClientFallbackFactory.class);
    private static final String CLIENT = "account";

    private final MeterRegistry meterRegistry;

    public AccountClientFallbackFactory(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public AccountClient create(Throwable cause) {
        String reason = FallbackSupport.classify(cause);

        return new AccountClient() {

            @Override
            public Result<Void> freeze(Map<String, Object> body) {
                FallbackSupport.record(meterRegistry, CLIENT, "freeze", reason);
                log.warn("account 服务调用失败 method=freeze body={} reason={}，下单将失败并回滚",
                        body, reason, cause);
                return Result.error(ResultCode.SERVICE_UNAVAILABLE, "账户服务暂时不可用，请稍后重试");
            }

            @Override
            public Result<Void> deduct(Map<String, Object> body) {
                FallbackSupport.record(meterRegistry, CLIENT, "deduct", reason);
                // 支付已成功但扣款失败，必须让消费者检查结果后抛异常，触发重试 / DLT
                log.error("account 服务调用失败 method=deduct body={} reason={}，扣款未完成，等待重试",
                        body, reason, cause);
                return Result.error(ResultCode.SERVICE_UNAVAILABLE, "账户服务暂时不可用，扣款未完成");
            }

            @Override
            public Result<Void> unfreeze(Map<String, Object> body) {
                FallbackSupport.record(meterRegistry, CLIENT, "unfreeze", reason);
                log.error("account 服务调用失败 method=unfreeze body={} reason={}，解冻失败，将由补偿任务重试",
                        body, reason, cause);
                return Result.error(ResultCode.SERVICE_UNAVAILABLE, "账户服务暂时不可用，解冻未完成");
            }
        };
    }
}
