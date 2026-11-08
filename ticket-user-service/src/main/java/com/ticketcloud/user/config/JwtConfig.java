package com.ticketcloud.user.config;

import com.ticketcloud.user.security.JwtUtil;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * JwtUtil 的装配点。
 *
 * 单独一个配置类，是为了让 JwtUtil 保持「就是个普通类」——
 * 单元测试可以直接 new 它，不用起 Spring 容器。
 */
@Configuration
public class JwtConfig {

    @Bean
    public JwtUtil jwtUtil(JwtProperties props) {
        return new JwtUtil(props.getSecret(), props.getExpireMinutes());
    }
}
