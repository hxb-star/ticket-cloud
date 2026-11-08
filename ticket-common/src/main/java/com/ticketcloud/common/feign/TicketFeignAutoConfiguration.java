package com.ticketcloud.common.feign;

import feign.RequestInterceptor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;

/**
 * 只在 Classpath 上存在 Feign 时才装配。
 *
 * 条件装配不是为了好看 —— ticket-gateway 依赖本模块但它是 WebFlux 栈、没有 Feign，
 * 无条件装配会让它在启动时因找不到 feign 类而失败。
 */
@AutoConfiguration
@ConditionalOnClass(RequestInterceptor.class)
public class TicketFeignAutoConfiguration {

    @Bean
    public FeignTraceInterceptor feignTraceInterceptor() {
        return new FeignTraceInterceptor();
    }
}
