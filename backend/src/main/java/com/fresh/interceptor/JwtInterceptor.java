package com.fresh.interceptor;

import com.fresh.common.JwtUtils;
import com.fresh.common.Result;
import com.fresh.common.TokenBlacklist;
import com.fresh.common.UserContext;
import com.fresh.entity.User;
import com.fresh.mapper.UserMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * JWT 鉴权拦截器：
 * - 请求头 Authorization: Bearer <token> 合法时，把 userId/role 写入 UserContext；
 * - 缺失或非法 token 时直接返回 401 JSON，不再放行业务接口。
 * 由 WebMvcConfig 注册，仅拦截 /api/**（/api/auth/** 放行）。
 *
 * <p>登录态实时校验（三重）：token 解析成功后——
 * 1) 回查用户状态：被平台禁用的账号立即失效（而非等到 token 自然过期）；
 * 2) 回查角色：角色变更即时生效，旧 token 不再持旧角色；
 * 3) 令牌黑名单：主动登出 / 被强制下线的账号，其签发于吊销时刻之前的令牌一律失效。
 * 代价是每个请求多一次主键查询，演示量级可忽略。</p>
 */
@Component
public class JwtInterceptor implements HandlerInterceptor {

    private final JwtUtils jwtUtils;
    private final ObjectMapper objectMapper;
    private final UserMapper userMapper;
    private final TokenBlacklist tokenBlacklist;

    public JwtInterceptor(JwtUtils jwtUtils, ObjectMapper objectMapper, UserMapper userMapper, TokenBlacklist tokenBlacklist) {
        this.jwtUtils = jwtUtils;
        this.objectMapper = objectMapper;
        this.userMapper = userMapper;
        this.tokenBlacklist = tokenBlacklist;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String authorization = request.getHeader("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            writeUnauthorized(response, "未登录或登录已过期");
            return false;
        }
        String token = authorization.substring(7);
        try {
            Claims claims = jwtUtils.parseToken(token);
            Long userId = claims.get("userId", Long.class);
            User user = userId == null ? null : userMapper.selectById(userId);
            if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
                writeUnauthorized(response, "账号不存在或已被禁用，请重新登录");
                return false;
            }
            // 令牌黑名单：主动登出 / 被禁用下线的账号，其旧令牌即时失效。
            // 签发时刻取毫秒精度（iatMs claim），与黑名单的毫秒吊销时刻比较，
            // 避免秒级 iat 在「同秒登出前签发 vs 登出后签发」上无法区分（BUG-21）。
            Long iatMs = claims.get("iatMs", Long.class);
            java.util.Date iat = claims.getIssuedAt();
            long issuedAtMs = iatMs != null ? iatMs : (iat == null ? 0 : iat.getTime());
            if (tokenBlacklist.isRevoked(userId, issuedAtMs)) {
                writeUnauthorized(response, "登录已失效，请重新登录");
                return false;
            }
            // 以数据库最新角色写入上下文：避免角色被调整后旧 token 仍持旧角色继续访问
            UserContext.setUserId(user.getId());
            UserContext.setRole(user.getRole());
            return true;
        } catch (Exception e) {
            writeUnauthorized(response, "登录状态无效，请重新登录");
            return false;
        }
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        // 请求结束必须清理 ThreadLocal，防止线程复用导致上下文串号
        UserContext.clear();
    }

    private void writeUnauthorized(HttpServletResponse response, String message) throws Exception {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=utf-8");
        response.getWriter().write(objectMapper.writeValueAsString(Result.error(401, message)));
    }
}
