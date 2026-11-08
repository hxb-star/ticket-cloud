package com.ticketcloud.movie.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Configuration;

/**
 * 热点参数限流的说明与加载时机备忘。
 *
 * 规则本身由 Nacos 下发（dataId = sentinel-movie-hot-rules），
 * 见 application.yml 的 spring.cloud.sentinel.datasource。
 *
 * 这里【不加载任何规则】，原因：Nacos 数据源在容器初始化阶段就加载了规则，
 * 而 ApplicationRunner 跑在它之后。如果这里再 loadRules，会覆盖 Nacos 的规则 ——
 * 实测症状是「Nacos 改了阈值、重启后却不生效」。
 */
@Configuration
public class MovieSentinelConfig implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(MovieSentinelConfig.class);

    @Override
    public void run(ApplicationArguments args) {
        log.info("Sentinel hot-param rules are loaded from Nacos (sentinel-movie-hot-rules)");
    }
}
