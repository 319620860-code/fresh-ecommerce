package com.fresh.interceptor;

import com.fresh.common.JwtUtils;
import com.fresh.common.UserContext;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 「可选登录」拦截器：用于既能匿名访问、又想对登录用户做个性化的公开接口（如智能推荐）。
 *
 * <p>与 {@link JwtInterceptor} 的区别：请求头里没有 token 或 token 非法时**不阻断请求**，
 * 仅跳过身份解析；token 合法时把 userId/role 写入 {@link UserContext}，业务层据此做个性化。</p>
 */
@Component
public class OptionalAuthInterceptor implements HandlerInterceptor {

    private final JwtUtils jwtUtils;

    public OptionalAuthInterceptor(JwtUtils jwtUtils) {
        this.jwtUtils = jwtUtils;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.startsWith("Bearer ")) {
            try {
                Claims claims = jwtUtils.parseToken(authorization.substring(7));
                UserContext.setUserId(claims.get("userId", Long.class));
                UserContext.setRole(claims.get("role", String.class));
            } catch (Exception ignored) {
                // 匿名访问：token 非法不阻断，只是拿不到身份
            }
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContext.clear();
    }
}
