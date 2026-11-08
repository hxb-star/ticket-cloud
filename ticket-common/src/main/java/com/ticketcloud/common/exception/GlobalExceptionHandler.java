package com.ticketcloud.common.exception;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常兜底。
 *
 * 只在 Servlet 栈的服务中生效；ticket-gateway 是 WebFlux 栈，不使用本类。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public Result<Void> handleBusiness(BusinessException e) {
        // 业务异常是预期内的，记 WARN 不记 ERROR，且不打堆栈（打堆栈会淹没真正的故障）
        log.warn("业务异常: {}", e.getMessage());
        return Result.error(e.getResultCode(), e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public Result<Void> handleUnknown(Exception e) {
        // 未知异常必须打全堆栈，但返回给用户的只有一句通用文案
        log.error("未处理异常", e);
        return Result.error(ResultCode.SYSTEM_ERROR);
    }
}
