package com.ticketcloud.user.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 用 @ConfigurationProperties 而不是散落的 @Value ——
 * 配置项的默认值和校验集中在一处，改错了只有一个地方要看。
 */
@ConfigurationProperties(prefix = "ticket.jwt")
public class JwtProperties {

    /** HMAC-SHA256 密钥，必须 >= 32 字节 */
    private String secret;

    /** 有效期（分钟），默认 120 */
    private long expireMinutes = 120;

    public String getSecret() { return secret; }
    public void setSecret(String secret) { this.secret = secret; }

    public long getExpireMinutes() { return expireMinutes; }
    public void setExpireMinutes(long expireMinutes) { this.expireMinutes = expireMinutes; }
}
