package com.fresh.common;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 统一响应体：所有接口返回 {code, message, data}。
 * code=200 成功，其余为失败（message 为可读的中文提示）。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class Result<T> {

    /** 200-成功；404-接口不存在；500-业务/系统失败 */
    private int code;
    private String message;
    private T data;

    public static <T> Result<T> success(T data) {
        return new Result<>(200, "success", data);
    }

    public static <T> Result<T> success() {
        return new Result<>(200, "success", null);
    }

    public static <T> Result<T> error(String message) {
        return new Result<>(500, message, null);
    }

    public static <T> Result<T> error(int code, String message) {
        return new Result<>(code, message, null);
    }
}
