package com.fresh.common;

/**
 * 授权拒绝（HTTP 403 语义）：已登录但当前角色不满足接口要求（如普通用户访问管理员模块）。
 *
 * <p>由 {@link GlobalExceptionHandler} 统一转成 {@code Result.error(403, message)}，
 * 与内部告警鉴权拒绝（{@code InternalAlertController} 返回 code 403）保持一致的返回码约定。
 * 区别于 {@link BizException}（业务可预期错误，返回 code 500）：本异常专指「身份合法但权限不足」。</p>
 */
public class ForbiddenException extends RuntimeException {

    public ForbiddenException(String message) {
        super(message);
    }
}
