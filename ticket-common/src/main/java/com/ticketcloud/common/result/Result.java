package com.ticketcloud.common.result;

/**
 * 全部 HTTP 接口的统一响应体。
 *
 * 刻意不依赖任何 JSON 库的注解 —— 加注解会把 common 模块和具体序列化实现绑死，
 * 序列化交给 Spring 的 message converter 处理。
 */
public class Result<T> {

    private int code;
    private String message;
    private T data;
    /**
     * 当前请求的链路 ID，由 {@code TraceIdResponseAdvice} 统一从 MDC 注入。
     *
     * 业务代码不要手动设置；它的唯一用途是让用户/前端在报错时能直接把 ID
     * 贴给排障人员，去 Zipkin 或 JSON 日志里查完整链路。
     */
    private String traceId;

    public Result() {}

    private Result(int code, String message, T data) {
        this.code = code;
        this.message = message;
        this.data = data;
    }

    public static <T> Result<T> success() {
        return new Result<>(ResultCode.SUCCESS.getCode(), ResultCode.SUCCESS.getMessage(), null);
    }

    public static <T> Result<T> success(T data) {
        return new Result<>(ResultCode.SUCCESS.getCode(), ResultCode.SUCCESS.getMessage(), data);
    }

    public static <T> Result<T> error(ResultCode rc) {
        return new Result<>(rc.getCode(), rc.getMessage(), null);
    }

    public static <T> Result<T> error(ResultCode rc, String message) {
        return new Result<>(rc.getCode(), message, null);
    }

    public boolean isSuccess() {
        return this.code == ResultCode.SUCCESS.getCode();
    }

    public int getCode() { return code; }
    public void setCode(int code) { this.code = code; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public T getData() { return data; }
    public void setData(T data) { this.data = data; }

    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
}
