package com.fresh.interceptor;

import com.fresh.common.ForbiddenException;
import com.fresh.common.RequireRole;
import com.fresh.common.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Arrays;

/**
 * 角色鉴权拦截器：读取处理方法（或所在类）上的 {@link RequireRole} 注解并校验当前登录角色。
 *
 * <p>注册顺序在 {@link JwtInterceptor} 之后，因此运行时 {@link UserContext} 已被填充。
 * 未标注注解的接口不做角色限制（仅要求登录，由 JWT 拦截器保证）。
 * 校验失败抛 {@link BizException}，由全局异常处理器统一转成业务错误响应。</p>
 */
@Component
public class RoleInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        RequireRole requireRole = handlerMethod.getMethodAnnotation(RequireRole.class);
        if (requireRole == null) {
            requireRole = handlerMethod.getBeanType().getAnnotation(RequireRole.class);
        }
        if (requireRole == null) {
            return true;
        }

        String role = UserContext.getRole();
        if (role != null && Arrays.asList(requireRole.value()).contains(role)) {
            return true;
        }

        String message = requireRole.message();
        if (message == null || message.isBlank()) {
            message = "仅 " + String.join(" / ", requireRole.value()) + " 角色可访问该模块";
        }
        throw new ForbiddenException(message);
    }
}
