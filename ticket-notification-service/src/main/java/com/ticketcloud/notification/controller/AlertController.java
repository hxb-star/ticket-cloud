package com.ticketcloud.notification.controller;

import com.ticketcloud.common.result.Result;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * AlertManager 的 webhook 接收端（计划 5 接入）。
 *
 * 为什么不用邮件：配 SMTP 是纯噪音，会掩盖「告警链路是否真的通」这个学习点。
 * webhook 打到自己服务上，告警原文立刻出现在日志里，而且这个动作本身
 * 也会被 ELK 采集到 —— 一次演练同时验证了告警和日志两条链路。
 */
@RestController
@RequestMapping("/api/alert")
public class AlertController {

    private static final Logger log = LoggerFactory.getLogger(AlertController.class);

    @PostMapping("/webhook")
    public Result<Void> webhook(@RequestBody Map<String, Object> payload) {
        Object alerts = payload.get("alerts");
        log.warn("收到告警 webhook: status={} alerts={}", payload.get("status"), alerts);
        return Result.success();
    }
}
