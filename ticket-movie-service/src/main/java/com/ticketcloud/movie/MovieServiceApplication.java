package com.ticketcloud.movie;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * scanBasePackages 必须比包声明宽一层到 com.ticketcloud ——
 * 否则 ticket-common 里的 GlobalExceptionHandler 不会被扫描到，
 * 业务异常会兜底成 500。
 */
@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@MapperScan("com.ticketcloud.movie.mapper")
@EnableFeignClients(basePackages = "com.ticketcloud.movie.client")
public class MovieServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(MovieServiceApplication.class, args);
    }
}
