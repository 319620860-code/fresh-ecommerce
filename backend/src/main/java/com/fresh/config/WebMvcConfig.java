package com.fresh.config;

import com.fresh.interceptor.EvidenceAccessInterceptor;
import com.fresh.interceptor.JwtInterceptor;
import com.fresh.interceptor.OptionalAuthInterceptor;
import com.fresh.interceptor.RoleInterceptor;
import com.fresh.interceptor.TrafficSourceInterceptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.MimeMappings;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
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

    /** 站外渠道标记（?src= → 请求头）收进请求上下文，建单时落库 */
    @Autowired
    private TrafficSourceInterceptor trafficSourceInterceptor;

    /**
     * 允许跨域的前端源（生产务必配置为具体域名，禁止留空/通配）：
     * 形如 "https://shop.example.com,https://admin.example.com"。
     * 留空则默认仅放行本机开发服务器（Vite 5173 等），避免误把接口暴露给所有站点。
     */
    @Value("${cors.allowed-origins:}")
    private String allowedOrigins;

    /**
     * 上传文件落盘根目录（与 FileUploadController / AfterSaleController 同源配置）。
     * URL 形如 /products/xxx.pdf、/evidence/xxx.jpg。
     */
    @Value("${upload.dir:./uploads}")
    private String uploadDir;

    @Autowired
    private EnumerationRateLimitInterceptor enumerationRateLimitInterceptor;

    /** 写接口频控（POST/PUT/DELETE/PATCH，按用户/IP；上传与设备上报豁免） */
    @Autowired
    private WriteRateLimitInterceptor writeRateLimitInterceptor;

    /** 售后凭证静态资源不经过 /api/**，单独注册「登录 + 工单归属」校验。 */
    @Autowired
    private EvidenceAccessInterceptor evidenceAccessInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 凭证访问控制：静态资源映射也必须校验登录态与归属
        registry.addInterceptor(evidenceAccessInterceptor)
                .addPathPatterns("/evidence/**")
                .order(-2);
        // 枚举限流：先于鉴权执行（公开端点也要限流）
        registry.addInterceptor(enumerationRateLimitInterceptor)
                .addPathPatterns("/api/products/scan", "/api/products/compare", "/api/geo/geocode")
                .order(0);
        // 渠道标记：先于鉴权，访客态进店也要收（登录后才下单时，标记已在上下文里）
        registry.addInterceptor(trafficSourceInterceptor)
                .addPathPatterns("/api/**")
                .order(-1);
        registry.addInterceptor(jwtInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/auth/login",      // 登录（无 token 可访问）
                        "/api/auth/register",   // 注册（无 token 可访问）
                        "/api/auth/sms/config",         // 短信通道策略（前端决定是否展示图形码）
                        "/api/auth/sms/send",           // 发送验证码（无 token）
                        "/api/auth/sms/login",          // 验证码登录（无 token）
                        "/api/auth/sms/login/confirm",  // 验证码登录确认（无 token）
                        "/api/auth/sms/reset",          // 验证码找回密码（无 token）
                        "/api/auth/sms/reset/confirm",  // 验证码找回确认（无 token）
                        "/api/auth/email/config",       // 邮箱通道策略
                        "/api/auth/email/send",         // 发送邮箱验证码（无 token；BIND 由绑定接口兜底）
                        "/api/auth/email/login",        // 邮箱验证码登录（无 token）
                        "/api/auth/captcha",            // 图形验证码（登录前公开获取）
                        "/api/payments/alipay/notify",  // 支付宝异步通知（支付宝服务器 POST，验签鉴权）
                        "/api/payments/alipay/return",  // 支付宝同步回跳结果页（GET，验签+查询）
                        "/api/payments/wechat/notify",  // 微信支付回调（微信服务器 POST，验签+解密）
                        "/api/payments/wechat/refund-notify", // 微信退款回调（同上）
                        // 设备上报通道：骑手端 H5 与车载温控探针无账号体系，凭订单级 HMAC 令牌放行
                        "/api/delivery/**",
                        "/api/cold-chain/report",
                        "/api/categories",      // 分类树（公开浏览）
                        "/api/categories/**",
                        "/api/delivery-zones",  // 配送区域（公开只读，结算页展示运费/起送价）
                        "/api/products",        // 商品列表（公开浏览）
                        "/api/products/search-suggest", // 搜索联想（公开，游客可用）
                        "/api/products/hot",    // 热销榜（公开）
                        "/api/products/recommend", // 智能推荐（公开；登录则个性化）
                        "/api/products/{id}",   // 商品详情（公开）
                        "/api/products/{id}/cold-chain", // 冷链温控曲线（D3 品质可视化，公开）
                        "/api/seckills",        // 秒杀活动列表（公开）
                        "/api/seckills/{id}",   // 秒杀活动详情（公开；抢购 /kill 仍需登录）
                        "/api/seckills/solar-term", // 节气秒杀专场页（公开浏览，不依赖登录态）
                        // 行为埋点：旁路能力，控制器里就写了「未登录静默忽略」。
                        // 这里必须放行——否则访客的 POST 在拦截器层就吃 401，
                        // 前端会清登录态并把首页跳成登录页（演示站镜像一直是放行的，两侧同口径）。
                        "/api/behaviors",
                        "/api/behaviors/batch",  // 批量曝光上报：与单条同口径（未登录静默忽略，不在这里 401）
                        "/api/presales",        // 预售活动列表（公开）
                        "/api/presales/{id}",   // 预售活动详情（公开；预约 /reserve 仍需登录）
                        "/api/blind-boxes",      // 惜食盲盒列表（公开）
                        "/api/blind-boxes/{id}", // 惜食盲盒详情（公开；购买 /order 仍需登录）
                        "/api/reviews/product/**", // 商品评价（公开）
                        "/api/config/**",          // 公开配置（满额免邮门槛等，无需登录）
                        "/api/public/promo-shops", // 品牌馆过审店铺（公开只读）
                        "/api/public/shops/**",    // 到店营业时段查询（公开只读）
                        "/api/public/promo-qr",    // 宣传页页尾二维码图片（公开分享页使用）
                        "/api/public/promo-img",   // 宣传页自定义图片（公开分享页使用）
                        "/api/internal/**",        // 内部告警入口：X-Alert-Token 共享密钥鉴权，不依赖登录态
                        "/error"
                )
                .order(1);

        // 角色鉴权：读取方法/类上的 @RequireRole 注解校验当前角色（必须排在 JWT 之后）
        registry.addInterceptor(roleInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/auth/login", "/api/auth/register",
                        "/api/auth/sms/config", "/api/auth/sms/send", "/api/auth/sms/login", "/api/auth/sms/login/confirm",
                        "/api/auth/sms/reset", "/api/auth/sms/reset/confirm",
                        "/api/auth/email/config", "/api/auth/email/send", "/api/auth/email/login",
                        "/api/auth/captcha",
                        "/api/payments/alipay/notify", "/api/payments/alipay/return",
                        "/api/payments/wechat/notify", "/api/payments/wechat/refund-notify",
                        "/api/delivery-zones",     // 公开只读，无用户角色概念
                        "/api/products/search-suggest", // 公开只读，无用户角色概念
                        "/api/public/promo-shops", // 公开只读，无用户角色概念
                        "/api/public/shops/**",    // 到店营业时段查询，无用户角色概念
                        "/api/public/promo-qr",    // 公开图片，无用户角色概念
                        "/api/public/promo-img",   // 公开图片，无用户角色概念
                        "/api/internal/**",   // 内部告警入口：无用户角色概念
                        "/error")
                .order(2);

        // 智能推荐/行为埋点：JWT 拦截器里放行（否则访客 401、前端会被踢到登录页），
        // 但仍要在这里解析 token——不然登录用户的个性化与埋点全部匿名丢掉。
        // 秒杀/预售列表同理：公开浏览，但登录后要回填「我已抢 / 我已预约」，
        // 少注册这几个路径会让 myKilledCount / myReservedCount 对登录用户恒为 0。
        registry.addInterceptor(optionalAuthInterceptor)
                .addPathPatterns("/api/products/recommend", "/api/behaviors", "/api/behaviors/batch",
                        "/api/seckills", "/api/seckills/{id}", "/api/seckills/solar-term",
                        "/api/presales", "/api/presales/{id}")
                .order(3);
        // 写接口频控：排在鉴权之后，优先按登录用户维度；公开写接口按 IP（上传/设备上报在拦截器内豁免）
        registry.addInterceptor(writeRateLimitInterceptor)
                .addPathPatterns("/api/**")
                .order(4);
    }

    /**
     * 静态资源缓存策略：
     * - index.html 与 SPA 兜底 no-cache，发新版立即生效；
     * - /assets/** 是 Vite 内容哈希产物，一年 immutable（与镜像 server.js 同口径，重复访问不再回源校验）；
     * - /products/** 商品图一天缓存（与镜像对齐）；上传文件名唯一，不存在同名覆盖读旧图。
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // 上传文件（商品图/质检报告/售后凭证）：必须先于下方 /** 显式注册。
        // 背景：本类注册 /** 只挂 classpath:/static/ 后，Spring Boot 检测到该 pattern 已被
        // 占用便不再注册默认静态链，application.yml 里的 file:./uploads/ 位置随之失效，
        // 导致真后端上所有用户上传文件 404（node mock 站有独立静态服务，线上未暴露）。
        Path uploadRoot = Paths.get(uploadDir).toAbsolutePath().normalize();
        registry.addResourceHandler("/assets/**")
                .addResourceLocations("classpath:/static/assets/")
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
        // 首屏预取脚本（frontend/public/prefetch/）：内容稳定、不含用户数据，与 /assets/** 同口径按年缓存。
        // 必须与 /** 的 no-cache 分开：预取的意义就是抢在入口 JS 之前发请求，
        // 若每次访问还要多一次 304 校验往返，反而比主 JS 发得更晚。
        // 该目录有独立 pattern（带 /**），PathResourceResolver 能正常解析到叶子文件；
        // 改动脚本时在 index.html 的引用上递增 ?v= 即可让客户端取新版本。
        registry.addResourceHandler("/prefetch/**")
                .addResourceLocations("classpath:/static/prefetch/")
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
        // 注意：资源映射匹配后 pattern 前缀会被剥离（/products/** + /products/a.pdf → 相对名 a.pdf），
        // 因此 location 必须直接指向叶子目录；再补 classpath 兜底以继续服务打进 jar 的种子商品图。
        registry.addResourceHandler("/products/**")
                .addResourceLocations(
                        "file:" + uploadRoot.resolve("products").toString().replace('\\', '/') + "/",
                        "classpath:/static/products/")
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic());
        registry.addResourceHandler("/evidence/**")
                .addResourceLocations(
                        "file:" + uploadRoot.resolve("evidence").toString().replace('\\', '/') + "/");
        registry.addResourceHandler("/index.html", "/", "/**")
                .addResourceLocations("classpath:/static/")
                .setCacheControl(CacheControl.noCache());
    }

    /**
     * 补 avif/webp 的 MIME 映射：Tomcat 默认表没有这两种格式，
     * 会以 application/octet-stream 下发，配合 nosniff 存在浏览器拒绝解码的风险。
     */
    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> imageMimeMappings() {
        return factory -> {
            MimeMappings mappings = new MimeMappings(MimeMappings.DEFAULT);
            mappings.add("avif", "image/avif");
            mappings.add("webp", "image/webp");
            factory.setMimeMappings(mappings);
        };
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
