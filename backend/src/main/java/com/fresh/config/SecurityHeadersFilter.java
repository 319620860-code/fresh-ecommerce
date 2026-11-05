package com.fresh.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 基础安全响应头：防 MIME 嗅探、防第三方页面嵌套、跨站跳转不泄露完整路径，并下发内容安全策略。
 *
 * <p>CSP 按本项目真实资源来源逐项放开，避免「一刀切严格策略导致白屏」：</p>
 * <ul>
 *   <li><b>default-src 'self'</b>：其余未显式声明的资源一律同源；</li>
 *   <li><b>script-src</b>：Vite 打包产物全部是同源外链脚本，只额外放行高德地图 JS SDK
 *       （{@code DeliveryTrackMap} 动态插入 {@code webapi.amap.com/maps}）；不放行 inline 脚本，
 *       页面里也没有内联脚本；</li>
 *   <li><b>style-src 'unsafe-inline'</b>：Element Plus 运行时注入行内 {@code <style>}、高德地图同样注入样式，
 *       这是本项目无法避免的内联样式来源；</li>
 *   <li><b>img-src</b>：同源（{@code /uploads}、{@code /products}）、base64/blob 预览（图片裁剪、扫码识别）
 *       以及商家自填的外链图片与地图瓦片——外链域名不可预知，放行 https/http 图片（图片不执行脚本，风险可控）；</li>
 *   <li><b>connect-src</b>：自身接口 + WorkBuddy 云服务（云端 OTP / OAuth）+ 高德地图服务；</li>
 *   <li><b>worker-src blob:</b>：echarts / 地图渲染使用 blob worker；</li>
 *   <li><b>object-src 'none'、base-uri 'self'、form-action 'self'、frame-ancestors 'self'</b>：收敛注入面。</li>
 * </ul>
 *
 * <p>注意：演示镜像 {@code web-preview/server.js} 直接托管静态产物，不经本过滤器，
 * 因此镜像侧不下发 CSP（仅作为后端不可用时的降级入口）。</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class SecurityHeadersFilter extends OncePerRequestFilter {

    static final String CSP = String.join("; ",
            "default-src 'self'",
            "script-src 'self' https://webapi.amap.com https://*.amap.com",
            "style-src 'self' 'unsafe-inline' https://webapi.amap.com https://*.amap.com",
            "img-src 'self' data: blob: https: http:",
            "font-src 'self' data:",
            "connect-src 'self' https://xianda-fresh-37800.app.workbuddy.host https://www.workbuddy.cn https://*.amap.com",
            "worker-src 'self' blob:",
            "frame-src 'self'",
            "object-src 'none'",
            "base-uri 'self'",
            "form-action 'self'",
            "frame-ancestors 'self'");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "SAMEORIGIN");
        response.setHeader("Referrer-Policy", "strict-origin-when-cross-origin");
        response.setHeader("Content-Security-Policy", CSP);
        // 与镜像 sendJson 的 no-store 对齐：接口返回含订单/地址等鉴权数据，禁止浏览器落盘复用
        if (request.getRequestURI().startsWith("/api/")) {
            response.setHeader("Cache-Control", "no-store");
        }
        chain.doFilter(request, response);
    }
}
