package com.fresh.config;

import com.fresh.common.ClientIpResolver;
import com.fresh.common.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 写接口频控（进程内滑动窗口，对齐 Mock lib/core.js 的 guardWrite）：
 * - 只作用于 POST/PUT/DELETE/PATCH，按「登录用户 → 设备 IP」维度，默认 120 次/分钟；
 * - 结算链路（建单 / 建支付单 / 合单支付）走独立额度，默认 40 次/分钟，单独计数：
 *   这两笔写属于同一次业务动作，挤在全局桶里会让「订单已建成、支付单被 429」；
 * - 上传（multipart）、埋点、设备上报、支付宝异步通知、内部告警豁免；
 * - 超出返回 HTTP 429，响应体与 EnumerationRateLimitInterceptor 保持同一风格。
 * 演示站口径；生产仍应交给网关/WAF 承担。
 */
@Component
public class WriteRateLimitInterceptor implements HandlerInterceptor {

    private static final int LIMIT = Integer.parseInt(
            System.getenv().getOrDefault("WRITE_RATE_LIMIT", "120"));
    private static final long WINDOW_MS = Long.parseLong(
            System.getenv().getOrDefault("WRITE_RATE_WINDOW_MS", "60000"));

    /** 结算链路独立额度（与 Mock SETTLE_LIMIT / SETTLE_WINDOW_MS / SETTLE_PATHS 同口径） */
    private static final int SETTLE_LIMIT = Integer.parseInt(
            System.getenv().getOrDefault("SETTLE_RATE_LIMIT", "40"));
    private static final long SETTLE_WINDOW_MS = Long.parseLong(
            System.getenv().getOrDefault("SETTLE_RATE_WINDOW_MS", "60000"));
    private static final Set<String> SETTLE_PATHS = Set.of(
            "/api/orders",
            "/api/payments/create",
            "/api/payments/wechat/prepay",
            "/api/payments/group/create");

    /** 高频或令牌式写路径豁免（与 Mock WRITE_EXEMPT 同口径） */
    private static final Set<String> EXEMPT = Set.of(
            "/api/behaviors",
            "/api/cold-chain/report",
            "/api/payments/alipay/notify",
            "/api/payments/wechat/notify",
            "/api/payments/wechat/refund-notify");

    private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> settleHits = new ConcurrentHashMap<>();

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        String method = request.getMethod();
        if (!("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method)
                || "DELETE".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method))) {
            return true;
        }
        // 上传走 multipart，单独由上传接口自己的体积/类型校验控制
        String contentType = request.getContentType();
        if (contentType != null && contentType.toLowerCase().startsWith("multipart/")) {
            return true;
        }
        String uri = request.getRequestURI();
        if (EXEMPT.contains(uri) || uri.startsWith("/api/internal/") || uri.startsWith("/api/delivery/")) {
            return true;
        }

        Long userId = UserContext.getUserId();
        String key = userId != null ? "u" + userId : "ip" + clientIp(request);
        boolean settle = SETTLE_PATHS.contains(uri);
        Map<String, Deque<Long>> bucket = settle ? settleHits : hits;
        int limit = settle ? SETTLE_LIMIT : LIMIT;
        long windowMs = settle ? SETTLE_WINDOW_MS : WINDOW_MS;
        Deque<Long> arr = bucket.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (arr) {
            long now = System.currentTimeMillis();
            while (!arr.isEmpty() && now - arr.peekFirst() > windowMs) {
                arr.pollFirst();
            }
            if (arr.size() >= limit) {
                response.setStatus(429);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"code\":429,\"message\":\"操作过于频繁，请稍后再试\",\"data\":null}");
                response.getWriter().flush();
                return false;
            }
            arr.addLast(now);
        }
        if (bucket.size() > 20000) {
            // 防止匿名 IP 维度无限增长：清理窗口已空的 key
            bucket.entrySet().removeIf(e -> {
                Deque<Long> d = e.getValue();
                synchronized (d) {
                    return d.isEmpty() || System.currentTimeMillis() - d.peekLast() > windowMs;
                }
            });
        }
        return true;
    }

    /** 客户端 IP：只信反代覆写的 X-Real-IP，绝不取 XFF 首段（否则换头即绕过频控） */
    private String clientIp(HttpServletRequest request) {
        return ClientIpResolver.resolve(request);
    }
}
