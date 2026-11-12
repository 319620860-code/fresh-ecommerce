package com.fresh.controller;

import com.fresh.algorithm.SolarTerm;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 深链的服务端分享文案（可分享性）：SPA 只有一个 index.html 标题，链接粘进聊天工具/浏览器
 * 就是一张空卡片。这里在页面路由上直出注入过 title / description / og:* 的 index.html。
 *
 * <p>与 Node 演示镜像 {@code web-preview/server.js} 的 {@code spaShareMeta} 逐字段同口径
 * （同一批路径、同一套取值与转义、同一个 {@code 20261103-14 → 11月3日 14点场} 纯函数），
 * 判据见 {@code tests/spa_share_meta_check.cjs}：同一条链接打两侧，og:title 必须逐字相等。
 * 认不出的路径不改写，保持通用标题，绝不让这层破坏 SPA 兜底。</p>
 *
 * <p>映射优先级：本类走 RequestMappingHandlerMapping（order 0），先于
 * {@code WebMvcConfig#addResourceHandlers} 里 {@code /**} 的静态兜底命中，
 * 所以 /product/1 这类深链由这里出 HTML，静态资源仍走原兜底。</p>
 */
@Controller
public class SpaMetaController {

    private static final Logger log = LoggerFactory.getLogger(SpaMetaController.class);

    private static final Pattern SESSION_TOKEN = Pattern.compile("^(\\d{4})(\\d{2})(\\d{2})-(\\d{2})$");
    private static final Pattern PRODUCT_PATH = Pattern.compile("^/product/(\\d+)$");

    private final ProductMapper productMapper;
    private final MerchantMapper merchantMapper;

    public SpaMetaController(ProductMapper productMapper, MerchantMapper merchantMapper) {
        this.productMapper = productMapper;
        this.merchantMapper = merchantMapper;
    }

    /** 分享卡片要覆盖的页面路由：商品详情、活动/场次、节气专场、盲盒、商品列表、品牌馆、扫码购 */
    @GetMapping(value = {"/product/*", "/promotion", "/products", "/solar-term", "/blind-box", "/brand-hall", "/scan",
            "/promo", "/promo/"},
            produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> page(HttpServletRequest request) {
        String path = request.getRequestURI();
        // 优先读预渲染产物 static/<route>/index.html，没有才退回 SPA 空壳
        String html = readIndex(path);
        if (html == null) {
            // 前端产物没打进 static（纯后端跑法）：明确 404，不假装渲染成功
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body("前端产物未构建（classpath:/static/index.html 缺失）");
        }
        Meta meta = shareMeta(request, path);
        String body = meta == null ? html : applyShareMeta(html, meta, origin(request));
        return ResponseEntity.ok()
                .contentType(MediaType.valueOf("text/html;charset=UTF-8"))
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    /** robots.txt：放开页面路径、挡掉 /api/，并指路 sitemap（与镜像 server.js 同口径） */
    @GetMapping(value = "/robots.txt", produces = MediaType.TEXT_PLAIN_VALUE + ";charset=UTF-8")
    public ResponseEntity<String> robots(HttpServletRequest request) {
        StringBuilder sb = new StringBuilder("User-agent: *\nAllow: /\nDisallow: /api/\n");
        String base = origin(request);
        if (!base.isEmpty()) {
            sb.append("Sitemap: ").append(base).append("/sitemap.xml\n");
        }
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_PLAIN)
                .cacheControl(CacheControl.noStore())
                .body(sb.toString());
    }

    /**
     * sitemap.xml：公开页 + 全部在售商品。读库失败就只出公开页——sitemap 缺几条商品
     * 只是少被收录，绝不能因为这个把站点地图打成 5xx。
     */
    @GetMapping(value = "/sitemap.xml", produces = "application/xml;charset=UTF-8")
    public ResponseEntity<String> sitemap(HttpServletRequest request) {
        String base = origin(request);
        List<String> paths = new java.util.ArrayList<>(List.of(
                "/", "/products", "/promotion", "/solar-term", "/blind-box", "/brand-hall", "/scan"));
        try {
            List<Product> ps = productMapper.selectList(
                    new LambdaQueryWrapper<Product>().select(Product::getId).eq(Product::getStatus, 1));
            for (Product p : ps) {
                paths.add("/product/" + p.getId());
            }
        } catch (Exception e) {
            log.warn("sitemap 取在售商品失败: {}", e.getMessage());
        }
        // lastmod：商品优先用 updated_at，栏目页用当天（即本次发版的构建日期）
        Map<String, String> lastmod = new HashMap<>();
        String buildDate = LocalDate.now().toString();
        for (String p : paths) lastmod.put(p, buildDate);
        try {
            List<Product> ps = productMapper.selectList(
                    new LambdaQueryWrapper<Product>().select(Product::getId, Product::getUpdatedAt)
                            .eq(Product::getStatus, 1));
            for (Product p : ps) {
                if (p.getUpdatedAt() != null) {
                    lastmod.put("/product/" + p.getId(), p.getUpdatedAt().toLocalDate().toString());
                }
            }
        } catch (Exception e) {
            log.warn("sitemap 取商品更新时间失败: {}", e.getMessage());
        }
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
        for (String p : paths) {
            sb.append("  <url><loc>").append(escAttr(base + p)).append("</loc>")
                    .append("<lastmod>").append(lastmod.getOrDefault(p, buildDate))
                    .append("</lastmod></url>\n");
        }
        sb.append("</urlset>\n");
        return ResponseEntity.ok()
                .contentType(MediaType.valueOf("application/xml;charset=UTF-8"))
                .cacheControl(CacheControl.noStore())
                .body(sb.toString());
    }

    /** 分享文案：类型、标题、描述、图（只有商品给）、规范链接。包内可见，单测直接构造 */
    record Meta(String type, String title, String description, String image, String url) {
    }

    /** 包内可见，单测直接构造 */
    Meta shareMeta(HttpServletRequest request, String path) {
        Matcher prod = PRODUCT_PATH.matcher(path);
        if (prod.matches()) {
            Product p = loadProduct(Long.parseLong(prod.group(1)));
            if (p == null) return null;
            String subtitle = blankTo(p.getSubtitle(), "产地直采 · 冷链直达");
            String desc = subtitle + " 现价 ¥" + plainPrice(p.getPrice()) + "/" + blankTo(p.getUnit(), "份")
                    + (notBlank(p.getOriginPlace()) ? " · 产地" + p.getOriginPlace() : "");
            return new Meta("product", p.getName() + " · 鲜达生鲜", desc, p.getMainImage(), path);
        }
        if ("/promotion".equals(path)) {
            String label = sessionLabel(request.getParameter("session"));
            String query = request.getQueryString();
            return new Meta("website",
                    label != null ? "活动 · " + label : "活动 · 限时秒杀与产地预售",
                    label != null
                            ? label + "：秒杀与预售共用一条场次轴，临期批次自动折扣，先到先得"
                            : "限时秒杀与产地预售共用一条场次轴，可按场次直达",
                    null, "/promotion" + (query == null ? "" : "?" + query));
        }
        if ("/solar-term".equals(path)) {
            SolarTerm.Term t = SolarTerm.current(LocalDate.now()).term();
            return new Meta("website", "节气秒杀专场 · " + t.name(),
                    t.name() + "当季好货的商家采纳推荐场次，" + blankTo(t.seasonLabel(), "") + "时令直采",
                    null, path);
        }
        if ("/blind-box".equals(path)) {
            String query = request.getQueryString();
            return new Meta("website", "惜食盲盒 · 临期批次打包低价",
                    "把到期前卖不完的批次打包出售，减少到期报废", null,
                    "/blind-box" + (query == null ? "" : "?" + query));
        }
        if ("/products".equals(path)) {
            String rawKw = request.getParameter("keyword");
            String kw = rawKw == null ? "" : rawKw.trim();
            String query = request.getQueryString();
            return new Meta("website",
                    kw.isEmpty() ? "全部商品 · 时令果蔬肉禽蛋水产" : "搜索「" + kw + "」 - 鲜达生鲜",
                    kw.isEmpty() ? "时令果蔬、肉禽蛋品、海鲜水产，产地直采、冷链直达"
                            : kw + " 的在售生鲜商品，产地直采、冷链直达",
                    null, "/products" + (query == null ? "" : "?" + query));
        }
        if ("/scan".equals(path)) {
            // /scan 参数化：?barcode= 合法且对应在售商品 → 直出该商品的分享卡，否则通用扫码文案
            Long pid = barcodeProductId(request.getParameter("barcode"));
            Product sp = pid == null ? null : loadProduct(pid);
            if (sp != null) {
                String query = request.getQueryString();
                return new Meta("product", sp.getName() + " · 鲜达生鲜",
                        "扫码直达 · " + blankTo(sp.getSubtitle(), "产地直采 · 冷链直达")
                                + " 现价 ¥" + plainPrice(sp.getPrice()) + "/" + blankTo(sp.getUnit(), "份"),
                        sp.getMainImage(), "/scan" + (query == null ? "" : "?" + query));
            }
            return new Meta("website", "扫码购 · 条码查商品",
                    "输入或扫描商品包装条码，直达在售商品", null, path);
        }
        if ("/brand-hall".equals(path)) {
            // 品牌深链：?shop=<id> 定位到具体商家，标题带店名；找不到/未过审退回通用文案
            String sid = request.getParameter("shop");
            Merchant m = null;
            if (sid != null && sid.matches("\\d{1,9}")) {
                try {
                    Merchant cand = merchantMapper.selectById(Long.parseLong(sid));
                    m = cand != null && "APPROVED".equals(cand.getAuditStatus()) ? cand : null;
                } catch (Exception e) {
                    log.warn("分享文案取商家失败 id={}: {}", sid, e.getMessage());
                }
            }
            if (m != null) {
                String query = request.getQueryString();
                return new Meta("website", "品牌馆 · " + m.getShopName(),
                        m.getShopName() + "：" + blankTo(m.getDescription(), "已认证入驻，产地直供全程冷链"),
                        null, "/brand-hall" + (query == null ? "" : "?" + query));
            }
            return new Meta("website", "品牌馆 · 认证入驻商家", "已认证入驻的生鲜商家与冷链资质", null, path);
        }
        return null;
    }

    /**
     * 条码 → 商品号：与 /api/products/scan 同一套规则（69 + 8 位商品号 + Luhn 校验位，
     * 见 ProductServiceImpl.scan 与镜像 routes/catalog.js），非法条码返回 null。
     * 包内可见，单测直接构造。
     */
    static Long barcodeProductId(String code) {
        String c = code == null ? "" : code.trim();
        if (c.length() != 11 || !c.startsWith("69") || !c.chars().allMatch(Character::isDigit) || !luhnValid(c)) {
            return null;
        }
        try {
            return Long.parseLong(c.substring(2, 10));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Luhn 校验（右侧起隔位翻倍），与 ProductServiceImpl#luhnValid 同实现 */
    static boolean luhnValid(String digits) {
        int sum = 0;
        boolean dbl = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (dbl) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            dbl = !dbl;
        }
        return sum % 10 == 0;
    }

    /** 上架中的商品才给分享文案；下架或不存在返回 null，页面保持通用标题 */
    private Product loadProduct(long id) {
        try {
            Product p = productMapper.selectById(id);
            return p != null && Integer.valueOf(1).equals(p.getStatus()) ? p : null;
        } catch (Exception e) {
            // 读库失败不该把页面打成 500，退化成通用标题即可
            log.warn("分享文案取商品失败 id={}: {}", id, e.getMessage());
            return null;
        }
    }

    /** 镜像里价格是 JS number（39.9），库里是 DECIMAL(10,2)（39.90）——不脱零两侧对不上 */
    static String plainPrice(BigDecimal price) {
        if (price == null) return "0";
        BigDecimal v = price.stripTrailingZeros();
        return v.scale() < 0 ? v.setScale(0).toPlainString() : v.toPlainString();
    }

    /** 与镜像 sessionLabel 同一个纯函数：令牌非法返回 null */
    static String sessionLabel(String token) {
        if (token == null) return null;
        Matcher m = SESSION_TOKEN.matcher(token);
        if (!m.matches()) return null;
        return Integer.parseInt(m.group(2)) + "月" + Integer.parseInt(m.group(3)) + "日 "
                + Integer.parseInt(m.group(4)) + "点场";
    }

    /** 改写 index.html：换标题、就地补 og:*、再把原有 description 的 content 换成同一句话 */
    static String applyShareMeta(String html, Meta meta, String origin) {
        String title = escAttr(meta.title());
        String desc = escAttr(meta.description());
        StringBuilder tags = new StringBuilder()
                .append("<meta property=\"og:type\" content=\"").append(escAttr(meta.type())).append("\" />\n    ")
                .append("<meta property=\"og:title\" content=\"").append(title).append("\" />\n    ")
                .append("<meta property=\"og:description\" content=\"").append(desc).append("\" />");
        if (notBlank(meta.image()) && !origin.isEmpty()) {
            tags.append("\n    <meta property=\"og:image\" content=\"")
                    .append(escAttr(origin + meta.image())).append("\" />");
        }
        if (!origin.isEmpty()) {
            tags.append("\n    <meta property=\"og:url\" content=\"")
                    .append(escAttr(origin + meta.url())).append("\" />");
        }
        String head = "<title>" + title + "</title>\n    " + tags;
        String out = html;
        int tStart = out.indexOf("<title>");
        int tEnd = tStart < 0 ? -1 : out.indexOf("</title>", tStart);
        if (tStart >= 0 && tEnd > tStart) {
            out = out.substring(0, tStart) + head + out.substring(tEnd + "</title>".length());
        }
        int at = out.indexOf("name=\"description\"");
        if (at >= 0) {
            int s = out.indexOf("content=\"", at);
            int e = s >= 0 ? out.indexOf('"', s + 9) : -1;
            if (s >= 0 && e > s) out = out.substring(0, s + 9) + desc + out.substring(e);
        }
        return out;
    }

    /** HTML 属性转义：商品名与搜索词都是可变内容，不转义就是反射型/存储型 XSS 面 */
    static String escAttr(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    /**
     * og:* 需要的绝对地址基座，三层取值（与镜像 {@code server.js#publicOrigin} 同口径）：
     * ① 显式公网基址 {@code SITE_PUBLIC_BASE}；② 网关转发的 {@code X-Forwarded-Host}（第一跳、形状校验）
     * 配 {@code X-Forwarded-Proto}；③ 请求自带 Host。
     * 线上网关把 Host 置成沙箱内网名，照它拼出的 og:image 外部爬虫抓不到，所以 ① 优先。
     */
    static String origin(HttpServletRequest request) {
        String cfg = System.getenv("SITE_PUBLIC_BASE") == null ? "" : System.getenv("SITE_PUBLIC_BASE").trim();
        if (!cfg.isEmpty()) {
            cfg = cfg.replaceAll("/+$", "");
            if (cfg.matches("(?i)^https?://.+")) return cfg;
        }
        String xfh = firstHop(request.getHeader("X-Forwarded-Host"));
        if (!xfh.isEmpty()) {
            String p = firstHop(request.getHeader("X-Forwarded-Proto"));
            return ("http".equals(p) ? "http://" : "https://") + xfh;
        }
        String host = request.getHeader("Host");
        return host == null || host.isBlank() ? "" : "http://" + host;
    }

    /** 取转发头的第一跳并验形状：这是外部可写的头，不校验就是主机头注入（og:url 会被投毒） */
    static String firstHop(String v) {
        if (v == null) return "";
        String s = v.split(",")[0].trim();
        if (s.length() > 253 || !s.matches("[A-Za-z0-9._-]{1,253}") || s.contains("..")) return "";
        return s;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String blankTo(String s, String def) {
        return notBlank(s) ? s : def;
    }

    /** 读取路由对应的预渲染 HTML；不存在时退回根 index.html（SPA 空壳） */
    private String readIndex(String path) {
        String normalized = path == null ? "/" : path;
        if (!"/".equals(normalized)) {
            String route = normalized.replaceAll("/+$", "");
            // 只允许静态路由字符，避免把请求 URI 当任意资源路径
            if (route.matches("^/[A-Za-z0-9/_-]+$")) {
                String prerendered = readResource("/static" + route + "/index.html");
                if (prerendered != null) return prerendered;
            }
        }
        return readResource("/static/index.html");
    }

    private String readResource(String resource) {
        try (InputStream in = getClass().getResourceAsStream(resource)) {
            if (in == null) return null;
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("读取 {} 失败: {}", resource, e.getMessage());
            return null;
        }
    }
}
