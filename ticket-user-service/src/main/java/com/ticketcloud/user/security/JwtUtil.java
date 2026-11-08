package com.ticketcloud.user.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;
import java.util.List;

/**
 * 全项目唯一接触 jjwt 的类。
 *
 * 密钥在构造时就建成 SecretKey（Keys.hmacShaKeyFor 会对过短的密钥抛
 * WeakKeyException）——这样配置写错会在【启动时】失败，而不是等第一个用户
 * 登录时才在运行期炸。
 *
 * 【刻意不加 @Component】：构造器要的是 String 和 long，Spring 没法自动装配
 * 这两个类型。装配交给 JwtConfig 里的 @Bean 方法，从 JwtProperties 取配置。
 * 手工 new 的单元测试因此也不受 Spring 影响。
 */
public class JwtUtil {

    private final SecretKey key;
    private final long expireMillis;

    public JwtUtil(String secret, long expireMinutes) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expireMillis = Duration.ofMinutes(expireMinutes).toMillis();
    }

    public String generate(Long userId, String username, List<String> perms) {
        long now = System.currentTimeMillis();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("username", username)
                .claim("perms", perms)
                .issuedAt(new Date(now))
                .expiration(new Date(now + expireMillis))
                .signWith(key)
                .compact();
    }

    /**
     * 解析并校验签名与有效期。任何问题都抛 JwtException（或其子类），
     * 调用方不需要区分「签名错」「过期」「格式错」——对用户而言都是「请重新登录」。
     */
    public Claims parse(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
