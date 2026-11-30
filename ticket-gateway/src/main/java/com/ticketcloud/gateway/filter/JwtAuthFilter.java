package com.ticketcloud.gateway.filter;

import com.ticketcloud.gateway.config.JwtProperties;
import com.ticketcloud.gateway.support.AdminPermissionRules;
import com.ticketcloud.gateway.support.UnauthorizedWriter;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 全局 JWT 鉴权。
 *
 * 这是「网关模式」的核心价值：token 只在网关校验一次，下游服务
 * 直接信任 X-User-Id 请求头。少了这层，每个服务都要各自实现一遍
 * 解析逻辑，密钥也会散布到 N 个地方。
 */
@Component
public class JwtAuthFilter implements GlobalFilter, Ordered {

    private final SecretKey key;
    private final UnauthorizedWriter unauthorizedWriter;

    /** 完全公开的路径前缀。注意 /api/seat/map 公开、/api/seat/lock 不公开。 */
    private static final List<String> PUBLIC_PREFIXES = List.of(
            "/api/user/register",
            "/api/user/login",
            "/api/movie/",
            "/api/schedule/",
            "/api/seat/map/",
            // 微信支付回调。微信没有 JWT，只能靠报文签名校验。
            // 真实微信回调走这个入口；mock 模式由模拟网关直连 payment-service。
            "/api/payment/notify/",
            // AlertManager 没有 JWT，只能放行。
            // ⚠ 生产环境必须补共享 token（Header 校验）或来源 IP 白名单 ——
            // 现在这个端点任何人都能 POST 任意内容。
            "/api/alert/webhook"
    );

    public JwtAuthFilter(JwtProperties props, UnauthorizedWriter unauthorizedWriter) {
        this.key = Keys.hmacShaKeyFor(props.getSecret().getBytes(StandardCharsets.UTF_8));
        this.unauthorizedWriter = unauthorizedWriter;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();

        if (isPublic(path)) {
            return chain.filter(exchange);
        }

        String auth = exchange.getRequest().getHeaders().getFirst("Authorization");
        if (auth == null || !auth.startsWith("Bearer ")) {
            return unauthorizedWriter.write(exchange.getResponse(), "未登录或登录已过期");
        }

        Claims claims;
        try {
            claims = Jwts.parser().verifyWith(key).build()
                    .parseSignedClaims(auth.substring(7)).getPayload();
        } catch (Exception e) {
            // 过期、签名错、格式错 —— 对用户而言都是「请重新登录」
            return unauthorizedWriter.write(exchange.getResponse(), "未登录或登录已过期");
        }

        if (path.startsWith("/api/admin/")) {
            String required = AdminPermissionRules.requiredPermission(
                    exchange.getRequest().getMethod().name(), path);
            List<?> perms = claims.get("perms", List.class);
            if (required == null || perms == null || !perms.contains(required)) {
                return unauthorizedWriter.writeForbidden(exchange.getResponse(), "没有权限");
            }
        }

        ServerHttpRequest mutated = exchange.getRequest().mutate()
                .headers(h -> {
                    // 覆盖而不是追加：防止客户端伪造 X-User-Id
                    h.set("X-User-Id", claims.getSubject());
                    // 不要把 token 透传给下游，减少泄露面
                    h.remove("Authorization");
                })
                .build();

        return chain.filter(exchange.mutate().request(mutated).build());
    }

    private boolean isPublic(String path) {
        return PUBLIC_PREFIXES.stream().anyMatch(path::startsWith);
    }

    @Override
    public int getOrder() {
        // 要比路由过滤更早执行（路由的 order 通常在 0 附近）
        return -100;
    }
}
