package com.ticketcloud.user.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
public class PasswordEncoderConfig {

    /**
     * 只引入 spring-security-crypto 取 BCrypt，不引完整的 Spring Security ——
     * 后者一进来就会自动开启整套过滤器链，把我们的接口全拦成 401，
     * 而那套默认行为和本项目的「网关统一鉴权」是冲突的。
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
