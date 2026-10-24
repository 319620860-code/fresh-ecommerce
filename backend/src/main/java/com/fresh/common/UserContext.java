package com.fresh.common;

/**
 * 登录上下文：基于 ThreadLocal 在当前请求线程内保存当前登录用户信息。
 * 由 JwtInterceptor 在 preHandle 写入、afterCompletion 清理，避免内存泄漏。
 */
public class UserContext {

    private static final ThreadLocal<Long> USER_ID = new ThreadLocal<>();
    private static final ThreadLocal<String> ROLE = new ThreadLocal<>();

    public static Long getUserId() {
        return USER_ID.get();
    }

    public static void setUserId(Long userId) {
        USER_ID.set(userId);
    }

    public static String getRole() {
        return ROLE.get();
    }

    public static void setRole(String role) {
        ROLE.set(role);
    }

    public static void clear() {
        USER_ID.remove();
        ROLE.remove();
    }
}
