package com.fresh.common;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 角色访问控制注解。
 *
 * <p>标注在 Controller 类或其方法上，要求当前登录用户的角色属于 {@link #value()} 之一，
 * 由 {@code RoleInterceptor} 在进入业务方法前统一校验，替代各控制器内手写的 assertXxx()。</p>
 *
 * <pre>{@code
 * @RequireRole("ADMIN")
 * @GetMapping("/overview")
 * public Result<PlatformOverviewVO> overview() { ... }
 * }</pre>
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequireRole {

    /** 允许访问的角色：MERCHANT / ADMIN / USER */
    String[] value();

    /** 越权时的提示文案；留空则按角色自动生成 */
    String message() default "";
}
