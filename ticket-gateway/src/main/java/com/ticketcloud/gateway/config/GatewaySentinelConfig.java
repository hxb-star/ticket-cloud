package com.ticketcloud.gateway.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Configuration;

/**
 * 网关层限流规则。
 *
 * 【用路由级规则，不用 API 分组】
 * 实测 API 分组（RESOURCE_MODE_CUSTOM_API_NAME）在这个版本组合下不生效：
 * 规则能加载、Dashboard 能看到，但请求永远不匹配。原因在适配器内部 ——
 * ApiDefinition 本身不含匹配逻辑，要靠 GatewayApiMatcherManager 的观察者
 * 刷新，而本项目里那个刷新没有被触发。
 * 路由级规则（RESOURCE_MODE_ROUTE_ID）实测可用。代价是规则要和
 * application.yml 里的路由 id 对齐。
 *
 * 【用 ApplicationRunner 而不是 @PostConstruct】
 * SCA 的 SentinelSCGAutoConfiguration 会在容器启动过程中初始化规则管理器，
 * @PostConstruct 跑在它之前，规则随后被覆盖成空 —— 症状是代码明明执行了、
 * 限流却完全不生效。ApplicationRunner 在容器完全就绪后运行，顺序才有保证。
 */
@Configuration
public class GatewaySentinelConfig implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(GatewaySentinelConfig.class);

    @Override
    public void run(ApplicationArguments args) {
        // 规则改由 Nacos 下发（见 application.yml 的 spring.cloud.sentinel.datasource）。
        //
        // 【为什么这里必须留空】Nacos 数据源在容器初始化阶段就加载了规则，
        // 而 ApplicationRunner 跑在它之后。如果这里再 loadRules，会【覆盖】
        // Nacos 里的规则 —— 症状是「Nacos 改了规则、重启后却不生效」。
        // 实测：Nacos 里把阈值改成 5，代码里留 200，重启后生效的是 200。
        log.info("Sentinel gateway rules are loaded from Nacos (sentinel-gateway-flow-rules)");
    }
}
