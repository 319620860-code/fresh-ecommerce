package com.fresh.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 枚举限流（进程内滑动窗口）：仅作用于公开枚举类读端点（扫码/参数对比），
 * 按「IP+路径」限制 60 次/分钟，超出返回 HTTP 429。演示口径；生产应由网关承担。
 */
@Component
public class EnumerationRateLimitInterceptor implements HandlerInterceptor {

    private static final int LIMIT = Integer.parseInt(
            System.getenv().getOrDefault("ENUM_RATE_LIMIT", "60"));
    private static final long WINDOW_MS = Long.parseLong(
            System.getenv().getOrDefault("ENUM_RATE_WINDOW_MS", "60000"));
    private static final Set<String> LIMITED = Set.of("/api/products/scan", "/api/products/compare");
    private final java.util.Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (!"GET".equalsIgnoreCase(request.getMethod()) || !LIMITED.contains(request.getRequestURI())) {
            return true;
        }
        String ip = request.getHeader("X-Forwarded-For");
        if (ip != null && !ip.isEmpty()) {
            ip = ip.split(",")[0].trim();
        } else {
            ip = request.getRemoteAddr();
        }
        String key = ip + "|" + request.getRequestURI();
        long now = System.currentTimeMillis();
        Deque<Long> arr = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (arr) {
            while (!arr.isEmpty() && now - arr.peekFirst() > WINDOW_MS) {
                arr.pollFirst();
            }
            if (arr.size() >= LIMIT) {
                response.setStatus(429);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"code\":429,\"message\":\"请求过于频繁，请稍后再试\",\"data\":null}");
                response.getWriter().flush();
                return false;
            }
            arr.addLast(now);
        }
        return true;
    }
}
