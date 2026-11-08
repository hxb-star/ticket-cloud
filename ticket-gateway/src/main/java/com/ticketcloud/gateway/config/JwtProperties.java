package com.ticketcloud.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ticket.jwt")
public class JwtProperties {

    /** 必须与 ticket-user-service 的签发密钥完全一致 */
    private String secret;

    public String getSecret() { return secret; }
    public void setSecret(String secret) { this.secret = secret; }
}
