package com.ticketcloud.payment.wechat;

public class WechatPayException extends RuntimeException {

    private final int httpStatus;
    private final String code;

    public WechatPayException(int httpStatus, String code, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public WechatPayException(int httpStatus, String code, String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public int getHttpStatus() { return httpStatus; }
    public String getCode() { return code; }
}
