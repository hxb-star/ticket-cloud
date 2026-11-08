package com.ticketcloud.user.controller;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.user.dto.ProfileResponse;
import com.ticketcloud.user.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 需要身份的端点。
 *
 * 这是计划 2 里唯一用到 UserContext 的地方，它演示了本项目的身份传递机制：
 * Controller **不解析 JWT**，只从 X-User-Id 请求头读。那个头由网关写入
 * （计划 3 实现）。现在没有网关，所以要人工带上这个头才能访问。
 */
@RestController
@RequestMapping("/api/user")
public class UserController {

    private final AuthService authService;

    public UserController(AuthService authService) {
        this.authService = authService;
    }

    @GetMapping("/profile")
    public Result<ProfileResponse> profile(HttpServletRequest request) {
        // 取不到会抛 BusinessException(UNAUTHORIZED)，由 GlobalExceptionHandler 兜底成 401
        Long userId = UserContext.requireUserId(request);
        return Result.success(authService.getProfile(userId));
    }
}
