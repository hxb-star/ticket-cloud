package com.ticketcloud.order.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Configuration;

/**
 * order → seat 调用的熔断规则说明与加载时机备忘。
 *
 * 规则本身由 Nacos 下发（dataId = sentinel-order-degrade-rules）。
 *
 * 【资源名的格式是最容易写错的地方】
 * Sentinel 的 Feign 整合用「METHOD:http://服务名/路径」作为资源名，
 * 例如 `POST:http://ticket-seat-service/api/seat/lock`。
 * 写成纯 URL（少了 `POST:`）或服务名都不会匹配 —— 规则静默失效。
 * 确认方式：调一次接口后看 `~/logs/csp/<app>-metrics.log` 里的资源名列。
 *
 * 这里【不加载任何规则】：Nacos 数据源在容器初始化阶段加载规则，
 * ApplicationRunner 跑在它之后，再 loadRules 会覆盖 Nacos 的配置。
 */
@Configuration
public class OrderSentinelConfig implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(OrderSentinelConfig.class);

    @Override
    public void run(ApplicationArguments args) {
        log.info("Sentinel degrade rules are loaded from Nacos (sentinel-order-degrade-rules)");
    }
}
