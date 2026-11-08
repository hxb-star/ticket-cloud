package com.ticketcloud.seat;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * ConfigurationPropertiesScan 在这里【不能省】——
 * SeatLockProperties 只有 @ConfigurationProperties、没有 @Component，
 * 不扫描它就不会被注册成 bean，SeatLockService 的构造器注入会在启动时
 * 报 "no qualifying bean of type 'SeatLockProperties'"。
 */
@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@ConfigurationPropertiesScan("com.ticketcloud.seat.config")
@MapperScan("com.ticketcloud.seat.mapper")
// 座位回收任务需要定时调度 + 反向查询订单状态（见 SeatReclaimService）。
@EnableScheduling
@EnableFeignClients(basePackages = "com.ticketcloud.seat.client")
public class SeatServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(SeatServiceApplication.class, args);
    }
}
