package com.ticketcloud.user;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 三个注解缺一不可，都有具体的失败症状：
 *
 * scanBasePackages —— 必须比包声明宽一层到 com.ticketcloud。
 *     否则 ticket-common 里的 GlobalExceptionHandler（在 com.ticketcloud.common.exception）
 *     不会被扫描到，业务异常会兜底成 500，而日志里看不出是扫描范围的问题。
 *
 * ConfigurationPropertiesScan —— 扫描 @ConfigurationProperties 类。
 *     JwtProperties 上只有 @ConfigurationProperties、没有 @Component，
 *     不加这个注解它就是个普通类，注入时会报 "no qualifying bean"。
 *
 * MapperScan —— 扫描 Mapper 接口。
 *     漏了会在启动时报 "Consider defining a bean of type '...Mapper'"，
 *     那个报错完全不提扫描配置。
 */
@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@ConfigurationPropertiesScan("com.ticketcloud.user.config")
@MapperScan("com.ticketcloud.user.mapper")
public class UserServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(UserServiceApplication.class, args);
    }
}
