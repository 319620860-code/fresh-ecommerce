package com.fresh.interceptor;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.JwtUtils;
import com.fresh.common.TokenBlacklist;
import com.fresh.component.RecentEvidenceRegistry;
import com.fresh.entity.AfterSaleTicket;
import com.fresh.entity.Merchant;
import com.fresh.entity.User;
import com.fresh.mapper.AfterSaleTicketMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.UserMapper;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Date;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 售后凭证访问控制：/evidence/** 是静态资源映射，不走 /api 的 JWT 拦截器。
 * 这里补上「登录 + 归属」校验，规则与镜像站保持一致：
 * <ol>
 *   <li>未登录 → 401；</li>
 *   <li>ADMIN → 放行；</li>
 *   <li>上传后 24 小时内的本人预览 → 放行；</li>
 *   <li>工单本人 / 工单所属商家 → 放行；</li>
 *   <li>其余 → 403。</li>
 * </ol>
 * 浏览器 img/a 子资源无法携带 Authorization 头，因此同时接受前端同步的
 * HttpOnly 之外的同源 Cookie（fresh_token），token 仍由服务端验签。
 */
@Component
public class EvidenceAccessInterceptor implements HandlerInterceptor {

    private static final Pattern EVIDENCE_NAME =
            Pattern.compile("^e_[0-9a-f]{16}\\.(jpg|jpeg|png|webp|pdf)$");

    private final JwtUtils jwtUtils;
    private final UserMapper userMapper;
    private final MerchantMapper merchantMapper;
    private final AfterSaleTicketMapper afterSaleTicketMapper;
    private final TokenBlacklist tokenBlacklist;
    private final RecentEvidenceRegistry recentEvidenceRegistry;

    public EvidenceAccessInterceptor(JwtUtils jwtUtils,
                                     UserMapper userMapper,
                                     MerchantMapper merchantMapper,
                                     AfterSaleTicketMapper afterSaleTicketMapper,
                                     TokenBlacklist tokenBlacklist,
                                     RecentEvidenceRegistry recentEvidenceRegistry) {
        this.jwtUtils = jwtUtils;
        this.userMapper = userMapper;
        this.merchantMapper = merchantMapper;
        this.afterSaleTicketMapper = afterSaleTicketMapper;
        this.tokenBlacklist = tokenBlacklist;
        this.recentEvidenceRegistry = recentEvidenceRegistry;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String uri = request.getRequestURI();
        String filename = uri.startsWith("/evidence/") ? uri.substring("/evidence/".length()) : "";
        if (!EVIDENCE_NAME.matcher(filename).matches()) {
            return deny(response, HttpServletResponse.SC_NOT_FOUND, "not found");
        }

        String token = resolveToken(request);
        if (token == null) {
            return deny(response, HttpServletResponse.SC_UNAUTHORIZED, "请先登录");
        }

        Claims claims;
        User user;
        try {
            claims = jwtUtils.parseToken(token);
            Long userId = claims.get("userId", Long.class);
            user = userId == null ? null : userMapper.selectById(userId);
            if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
                return deny(response, HttpServletResponse.SC_UNAUTHORIZED, "账号不存在或已被禁用，请重新登录");
            }
            Long iatMs = claims.get("iatMs", Long.class);
            Date issuedAt = claims.getIssuedAt();
            long issuedAtMs = iatMs != null ? iatMs : (issuedAt == null ? 0 : issuedAt.getTime());
            if (tokenBlacklist.isRevoked(user.getId(), issuedAtMs)) {
                return deny(response, HttpServletResponse.SC_UNAUTHORIZED, "登录已失效，请重新登录");
            }
        } catch (Exception e) {
            return deny(response, HttpServletResponse.SC_UNAUTHORIZED, "登录状态无效，请重新登录");
        }

        // 凭证属于敏感数据，禁止任何中间缓存
        response.setHeader("Cache-Control", "private, no-store");

        if ("ADMIN".equalsIgnoreCase(user.getRole())) {
            return true;
        }
        if (recentEvidenceRegistry.canPreview(filename, user.getId())) {
            return true;
        }

        List<AfterSaleTicket> tickets = afterSaleTicketMapper.selectList(
                new LambdaQueryWrapper<AfterSaleTicket>()
                        .like(AfterSaleTicket::getEvidenceUrls, filename));
        Long merchantId = null;
        if ("MERCHANT".equalsIgnoreCase(user.getRole())) {
            Merchant merchant = merchantMapper.selectOne(
                    new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, user.getId()).last("LIMIT 1"));
            merchantId = merchant == null ? null : merchant.getId();
        }
        for (AfterSaleTicket ticket : tickets) {
            if (!containsEvidence(ticket.getEvidenceUrls(), filename)) {
                continue;
            }
            if (user.getId().equals(ticket.getUserId())) {
                return true;
            }
            if (merchantId != null && merchantId.equals(ticket.getMerchantId())) {
                return true;
            }
        }
        return deny(response, HttpServletResponse.SC_FORBIDDEN, "无权访问该凭证");
    }

    private static boolean containsEvidence(String urls, String filename) {
        if (urls == null || urls.isEmpty()) {
            return false;
        }
        for (String raw : urls.split(",")) {
            String value = raw.trim();
            int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
            if (slash >= 0) {
                value = value.substring(slash + 1);
            }
            if (filename.equals(value)) {
                return true;
            }
        }
        return false;
    }

    private static String resolveToken(HttpServletRequest request) {
        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.startsWith("Bearer ")) {
            return authorization.substring(7);
        }
        String custom = request.getHeader("X-Auth-Token");
        if (custom != null && !custom.isBlank()) {
            return custom;
        }
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if ("fresh_token".equals(cookie.getName()) || "token".equals(cookie.getName())) {
                    String value = cookie.getValue();
                    if (value != null && !value.isBlank()) {
                        return value;
                    }
                }
            }
        }
        return null;
    }

    private static boolean deny(HttpServletResponse response, int status, String message) throws Exception {
        response.setStatus(status);
        response.setContentType("text/plain;charset=UTF-8");
        response.setHeader("Cache-Control", "private, no-store");
        response.getWriter().write(message);
        return false;
    }
}
