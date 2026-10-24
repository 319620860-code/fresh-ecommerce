package com.fresh.common;

/**
 * 业务异常：可预期的人工输入/状态错误（如用户名已存在、库存不足）。
 * 由 GlobalExceptionHandler 统一转换为 Result.error，HTTP 状态仍为 200。
 */
public class BizException extends RuntimeException {

    public BizException(String message) {
        super(message);
    }

    public BizException(String message, Throwable cause) {
        super(message, cause);
    }
}
