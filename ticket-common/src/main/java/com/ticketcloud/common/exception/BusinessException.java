package com.ticketcloud.common.exception;

import com.ticketcloud.common.result.ResultCode;

/**
 * 可直接展示给用户的业务异常。
 *
 * message 会被原样回传给调用方，所以【不要】把内部细节（SQL、连接串、堆栈信息）放进来。
 * 需要记录细节时用 log，不要用异常消息。
 */
public class BusinessException extends RuntimeException {

    private final ResultCode resultCode;

    public BusinessException(ResultCode resultCode) {
        super(resultCode.getMessage());
        this.resultCode = resultCode;
    }

    public BusinessException(ResultCode resultCode, String message) {
        super(message);
        this.resultCode = resultCode;
    }

    public ResultCode getResultCode() { return resultCode; }
}
