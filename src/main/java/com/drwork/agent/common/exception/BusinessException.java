package com.drwork.agent.common.exception;

import lombok.Getter;

/**
 * 业务异常
 */
@Getter
public class BusinessException extends RuntimeException {

    private final int code;

    /** 机器可读的业务错误码（部分旧调用方未传，允许为 null） */
    private final String errorCode;

    public BusinessException(String message) {
        super(message);
        this.code = 400;
        this.errorCode = null;
    }

    public BusinessException(int code, String message) {
        super(message);
        this.code = code;
        this.errorCode = null;
    }

    public BusinessException(int code, String message, String error) {
        super(message);
        this.code = code;
        this.errorCode = error;
    }
}
