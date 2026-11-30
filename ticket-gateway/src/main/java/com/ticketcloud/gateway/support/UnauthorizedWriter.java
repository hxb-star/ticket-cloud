package com.ticketcloud.gateway.support;

import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

/**
 * 统一的 401 / 403 响应体。
 *
 * 网关是 WebFlux，不能复用 ticket-common 里的 GlobalExceptionHandler
 * （那是 Servlet 栈的 @RestControllerAdvice）。所以这里手写响应。
 *
 * 字段与 Result 保持一致，前端可以用同一套解析逻辑。
 */
@Component
public class UnauthorizedWriter {

    public Mono<Void> write(ServerHttpResponse response, String message) {
        return write(response, HttpStatus.UNAUTHORIZED, 401, message);
    }

    public Mono<Void> writeForbidden(ServerHttpResponse response, String message) {
        return write(response, HttpStatus.FORBIDDEN, 403, message);
    }

    private Mono<Void> write(ServerHttpResponse response, HttpStatus status,
                             int code, String message) {
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"code\":" + code + ",\"message\":\"" + message
                + "\",\"data\":null,\"success\":false}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        // 这是“组装”而非“执行”——真正把字节刷到网络上的动作，由 Netty 事件循环在订阅时完成。
        return response.writeWith(Mono.just(buffer));
    }
}
