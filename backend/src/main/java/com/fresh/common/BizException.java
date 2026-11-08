package com.fresh.common;

/**
 * 业务异常：可预期的人工输入/状态错误（如用户名已存在、库存不足）。
 * 由 GlobalExceptionHandler 统一转换为 Result.error，HTTP 状态仍为 200。
 *
 * <p>错误码默认 500（沿用存量口径）；需要前端可识别的业务拒绝（如规格失效、商品不可购买）
 * 可显式指定 code（如 409），由 GlobalExceptionHandler 原样透传。</p>
 */
public class BizException extends RuntimeException {

    /** 业务错误码，默认 500 */
    private final int code;

    public BizException(String message) {
        this(500, message);
    }

    public BizException(int code, String message) {
        super(message);
        this.code = code;
    }

    public BizException(String message, Throwable cause) {
        this(500, message, cause);
    }

    public BizException(int code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
