package com.ticketcloud.common.context;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 下游服务获取当前用户身份的唯一入口。
 *
 * 身份由 ticket-gateway 解析 JWT 后写入 X-User-Id 请求头。
 * 下游服务【不要】自己解析 token —— 网关已经做过，重复做只会带来不一致，
 * 而且会把 JWT 密钥散布到每个服务里。
 */
public final class UserContext {

    public static final String USER_ID_HEADER = "X-User-Id";

    private UserContext() {}

    public static Long requireUserId(HttpServletRequest request) {
        String v = request.getHeader(USER_ID_HEADER);
        if (v == null || v.isBlank()) {
            // 走到这里说明请求没经过网关，或网关的白名单配错了
            throw new BusinessException(ResultCode.UNAUTHORIZED, "缺少用户身份，请重新登录");
        }
        try {
            return Long.valueOf(v);
        } catch (NumberFormatException e) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "用户身份格式非法");
        }
    }

    /**
     * 取用户身份，取不到返回 null。
     * 用于「登录可选」的场景，避免调用方为了判空去 catch 异常。
     */
    public static Long findUserId(HttpServletRequest request) {
        String v = request.getHeader(USER_ID_HEADER);
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
