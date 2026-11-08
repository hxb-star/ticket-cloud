package com.ticketcloud.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 只扫描本模块，【不要】用 scanBasePackages = "com.ticketcloud"。
 *
 * ticket-common 里的 GlobalExceptionHandler 是 Servlet 栈的 @RestControllerAdvice，
 * 在 WebFlux 下依然会被当成 @ControllerAdvice 生效。它会把 Sentinel 的
 * BlockException 兜成 {"code":500,"message":"系统繁忙"} —— 限流明明触发了，
 * 客户端看到的却是 500，而且 HTTP 状态是 200。网关也不需要 common 里的
 * Feign 拦截器这类东西，所以直接不扫。
 */
@SpringBootApplication
@ConfigurationPropertiesScan("com.ticketcloud.gateway.config")
public class GatewayApplication {
    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
