package com.ticketcloud.order;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * EnableFeignClients 的 basePackages 显式写出来，将来把 client 挪到别的包时才不会突然失效。
 * EnableScheduling 是超时关单的定时任务需要的。
 */
@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@ConfigurationPropertiesScan("com.ticketcloud.order.config")
@MapperScan("com.ticketcloud.order.mapper")
@EnableFeignClients(basePackages = "com.ticketcloud.order.client")
@EnableScheduling
public class OrderServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }
}
