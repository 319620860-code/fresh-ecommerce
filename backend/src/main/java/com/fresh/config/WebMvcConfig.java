package com.fresh.config;

import com.fresh.interceptor.JwtInterceptor;
import com.fresh.interceptor.OptionalAuthInterceptor;
import com.fresh.interceptor.RoleInterceptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

/**
 * MVC 配置：
 * 1. 注册鉴权拦截器链：JWT 登录校验(order=1) → 角色校验(order=2)；
 * 2. 智能推荐接口走「可选登录」：匿名可用、登录后个性化；
 * 3. 跨域配置（前端 Vite 开发服务器 5173 直连 8081）。
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    @Autowired
    private JwtInterceptor jwtInterceptor;

    @Autowired
    private RoleInterceptor roleInterceptor;

    @Autowired
    private OptionalAuthInterceptor optionalAuthInterceptor;

    /**
     * 允许跨域的前端源（生产务必配置为具体域名，禁止留空/通配）：
     * 形如 "https://shop.example.com,https://admin.example.com"。
     * 留空则默认仅放行本机开发服务器（Vite 5173 等），避免误把接口暴露给所有站点。
     */
    @Value("${cors.allowed-origins:}")
    private String allowedOrigins;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(jwtInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/auth/login",      // 登录（无 token 可访问）
                        "/api/auth/register",   // 注册（无 token 可访问）
                        "/api/auth/sms/send",           // 发送验证码（无 token）
                        "/api/auth/sms/login",          // 验证码登录（无 token）
                        "/api/auth/sms/login/confirm",  // 验证码登录确认（无 token）
                        "/api/auth/sms/reset",          // 验证码找回密码（无 token）
                        "/api/auth/sms/reset/confirm",  // 验证码找回确认（无 token）
                        "/api/auth/captcha",            // 图形验证码（登录前公开获取）
                        "/api/categories",      // 分类树（公开浏览）
                        "/api/categories/**",
                        "/api/products",        // 商品列表（公开浏览）
                        "/api/products/hot",    // 热销榜（公开）
                        "/api/products/recommend", // 智能推荐（公开；登录则个性化）
                        "/api/products/{id}",   // 商品详情（公开）
                        "/api/products/{id}/cold-chain", // 冷链温控曲线（D3 品质可视化，公开）
                        "/api/seckills",        // 秒杀活动列表（公开）
                        "/api/seckills/{id}",   // 秒杀活动详情（公开；抢购 /kill 仍需登录）
                        "/api/presales",        // 预售活动列表（公开）
                        "/api/presales/{id}",   // 预售活动详情（公开；预约 /reserve 仍需登录）
                        "/api/reviews/product/**", // 商品评价（公开）
                        "/api/config/**",          // 公开配置（满额免邮门槛等，无需登录）
                        "/api/internal/**",        // 内部告警入口：X-Alert-Token 共享密钥鉴权，不依赖登录态
                        "/error"
                )
                .order(1);

        // 角色鉴权：读取方法/类上的 @RequireRole 注解校验当前角色（必须排在 JWT 之后）
        registry.addInterceptor(roleInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/auth/login", "/api/auth/register",
                        "/api/auth/sms/send", "/api/auth/sms/login", "/api/auth/sms/login/confirm",
                        "/api/auth/sms/reset", "/api/auth/sms/reset/confirm",
                        "/api/auth/captcha",
                        "/api/internal/**",   // 内部告警入口：无用户角色概念
                        "/error")
                .order(2);

        // 智能推荐：可选登录——有 token 则解析身份用于个性化，没有也不阻断
        registry.addInterceptor(optionalAuthInterceptor)
                .addPathPatterns("/api/products/recommend")
                .order(3);
    }

    /**
     * 静态资源缓存策略：index.html 禁止缓存（no-cache，需回源校验），
     * 否则前端发新版后浏览器可能仍用旧页面引用旧 hash 资源，导致「改了没生效」。
     * 带 content hash 的 assets 仍走默认启发式缓存（命中 304 也很快，本机演示无压力）。
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/index.html", "/", "/**")
                .addResourceLocations("classpath:/static/")
                .setCacheControl(CacheControl.noCache());
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // 允许的来源：优先取配置 cors.allowed-origins（生产填具体前端域名）；
        // 未配置时回退到本机开发服务器（Vite 5173 等），绝不开放通配符 *。
        // 早期曾误用 allowedOriginPatterns("*") + allowCredentials(true)：任意站点可携带凭证跨域调用，
        // 等于把接口暴露给所有网页，已收敛为「配置化显式白名单」。
        String[] origins;
        if (allowedOrigins == null || allowedOrigins.isBlank()) {
            origins = new String[]{"http://localhost:*", "http://127.0.0.1:*"};
        } else {
            origins = Arrays.stream(allowedOrigins.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toArray(String[]::new);
        }
        registry.addMapping("/**")
                .allowedOriginPatterns(origins)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders("X-Trace-Id")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
