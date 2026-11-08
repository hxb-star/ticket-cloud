package com.ticketcloud.user.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JwtUtilTest {

    private static final String SECRET = "ticket-cloud-local-dev-secret-key-please-change-in-production";
    private final JwtUtil jwtUtil = new JwtUtil(SECRET, 120);

    @Test
    void generate_then_parse_round_trips_user_id_and_username() {
        String token = jwtUtil.generate(42L, "alice", List.of("order:create"));

        Claims claims = jwtUtil.parse(token);
        assertEquals("42", claims.getSubject());
        assertEquals("alice", claims.get("username", String.class));
        assertEquals(List.of("order:create"), claims.get("perms", List.class));
    }

    @Test
    void parse_rejects_token_signed_with_another_key() {
        JwtUtil other = new JwtUtil("another-secret-key-that-is-long-enough-for-hmac-256!!", 120);
        String foreign = other.generate(1L, "bob", List.of());

        assertThrows(JwtException.class, () -> jwtUtil.parse(foreign));
    }

    @Test
    void parse_rejects_garbage() {
        assertThrows(JwtException.class, () -> jwtUtil.parse("not.a.jwt"));
    }

    @Test
    void expired_token_is_rejected() {
        JwtUtil shortLived = new JwtUtil(SECRET, -1);   // 已过期
        String token = shortLived.generate(1L, "alice", List.of());

        assertThrows(JwtException.class, () -> jwtUtil.parse(token));
    }

    @Test
    void short_secret_is_rejected_at_construction() {
        // HMAC-SHA256 要求密钥 >= 256 位，短密钥必须在构造时就炸，
        // 而不是等到第一次签发 token 才炸
        assertThrows(Exception.class, () -> new JwtUtil("too-short", 120));
    }
}
