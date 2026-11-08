package com.ticketcloud.common.result;

import com.ticketcloud.common.exception.BusinessException;

/**
 * 把下游服务返回的 Result 转成异常。
 *
 * 为什么需要它：本项目的 Controller 在业务失败时仍返回 HTTP 200，
 * 错误码在响应体的 code 字段里。所以 Feign 调用不会抛异常 ——
 * 不检查 code 的话，「座位被别人抢了」会被当成成功继续往下走，
 * 最终症状是「座位没锁上，但订单创建成功了」。
 */
public final class ResultChecks {

    private ResultChecks() {}

    public static <T> T value(Result<T> r) {
        check(r);
        return r.getData();
    }

    public static void check(Result<?> r) {
        if (r == null) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "下游服务无响应");
        }
        if (!r.isSuccess()) {
            throw new BusinessException(mapCode(r.getCode()), r.getMessage());
        }
    }

    /**
     * 保留下游的状态码语义，不要把 409 全都压成 500。
     *
     * 注意 INSUFFICIENT_BALANCE 和 BAD_REQUEST 的 code 都是 400，
     * 这里只能映射成 BAD_REQUEST —— 但 message 是原样保留的，
     * 用户看到的仍然是「余额不足」，不会误判。
     */
    private static ResultCode mapCode(int code) {
        return switch (code) {
            case 400 -> ResultCode.BAD_REQUEST;
            case 401 -> ResultCode.UNAUTHORIZED;
            case 403 -> ResultCode.FORBIDDEN;
            case 404 -> ResultCode.NOT_FOUND;
            case 409 -> ResultCode.SEAT_OCCUPIED;
            case 503 -> ResultCode.SERVICE_UNAVAILABLE;
            default -> ResultCode.BUSINESS_ERROR;
        };
    }
}
