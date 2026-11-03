package com.fresh.controller;

import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 深链分享文案的**字面值**测试：期望串与镜像侧 {@code tests/spa_share_meta_check.cjs}
 * 逐字相同——同一份期望写两侧，才是双侧同口径的证据；只测一侧会漂。
 *
 * <p>测的是纯函数（令牌转文案、HTML 转义、价格脱零、index.html 改写），不起服务器、不连库。</p>
 */
class SpaMetaControllerTest {

    /** 与镜像 index.html 同构的最小壳：标题 + 一条跨三行的 description meta */
    private static final String INDEX_HTML = """
            <!DOCTYPE html>
            <html lang="zh-CN">
              <head>
                <meta charset="UTF-8" />
                <title>鲜达生鲜 - 产地直采 · 冷链直达 · 新鲜不隔夜</title>
                <meta
                  name="description"
                  content="鲜达生鲜 B2C 电商平台：时令果蔬、肉禽蛋品、海鲜水产产地直采。"
                />
              </head>
              <body><div id="app"></div></body>
            </html>
            """;

    @Test
    @DisplayName("场次令牌 → 人读文案：20261103-14 = 11月3日 14点场")
    void sessionLabelFormatsToken() {
        assertEquals("11月3日 14点场", SpaMetaController.sessionLabel("20261103-14"));
        assertEquals("1月5日 8点场", SpaMetaController.sessionLabel("20270105-08"));
    }

    @Test
    @DisplayName("非法令牌不给文案（保持通用标题，不硬凑）")
    void sessionLabelRejectsGarbage() {
        assertNull(SpaMetaController.sessionLabel(null));
        assertNull(SpaMetaController.sessionLabel(""));
        assertNull(SpaMetaController.sessionLabel("2026-11-03-14"));
        assertNull(SpaMetaController.sessionLabel("2026113-14"));
        assertNull(SpaMetaController.sessionLabel("20261103-145"));
        assertNull(SpaMetaController.sessionLabel("20261103_14"));
    }

    @Test
    @DisplayName("库里 DECIMAL(10,2) 的 39.90 渲染成 39.9，与镜像 JS number 同形")
    void priceDropsTrailingZeros() {
        assertEquals("39.9", SpaMetaController.plainPrice(new BigDecimal("39.90")));
        assertEquals("5", SpaMetaController.plainPrice(new BigDecimal("5.00")));
        assertEquals("0.85", SpaMetaController.plainPrice(new BigDecimal("0.85")));
        assertEquals("0", SpaMetaController.plainPrice(null));
    }

    @Test
    @DisplayName("属性转义：& < > \" ' 全覆盖，堵住商品名/搜索词里的注入")
    void escapesAttributeValues() {
        assertEquals("&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;",
                SpaMetaController.escAttr("\"><script>alert(1)</script>"));
        assertEquals("A&amp;B&#39;s", SpaMetaController.escAttr("A&B's"));
        assertEquals("", SpaMetaController.escAttr(null));
    }

    @Test
    @DisplayName("改写后：标题换掉、og:* 补齐、原 description 的 content 同步成同一句话")
    void rewritesTitleAndDescription() {
        SpaMetaController.Meta meta = new SpaMetaController.Meta(
                "website", "活动 · 11月3日 14点场", "11月3日 14点场：秒杀与预售共用一条场次轴，临期批次自动折扣，先到先得",
                null, "/promotion?session=20261103-14");
        String out = SpaMetaController.applyShareMeta(INDEX_HTML, meta, "http://127.0.0.1:8080");

        assertTrue(out.contains("<title>活动 · 11月3日 14点场</title>"), "标题要换成场次标题");
        assertFalse(out.contains("产地直采 · 冷链直达 · 新鲜不隔夜"), "全站通用标题必须被替掉");
        assertTrue(out.contains("<meta property=\"og:title\" content=\"活动 · 11月3日 14点场\" />"), "og:title 与标题同句");
        assertTrue(out.contains("<meta property=\"og:type\" content=\"website\" />"));
        assertTrue(out.contains("<meta property=\"og:url\" content=\"http://127.0.0.1:8080/promotion?session=20261103-14\" />"),
                "og:url 要带查询串，否则分享出去的是另一场");
        assertFalse(out.contains("og:image"), "没有真图就不硬塞占位图");
        assertTrue(out.contains("content=\"11月3日 14点场：秒杀与预售共用一条场次轴，临期批次自动折扣，先到先得\""),
                "原 description 换同一句话（爬虫取第一条描述）");
        assertFalse(out.contains("时令果蔬、肉禽蛋品"), "旧的通用描述要消失，不能留成两条描述");
    }

    @Test
    @DisplayName("商品卡片：有主图才给 og:image，且给成绝对地址")
    void productCardCarriesAbsoluteImage() {
        SpaMetaController.Meta meta = new SpaMetaController.Meta(
                "product", "山东烟台红富士苹果 5kg 礼盒装 · 鲜达生鲜",
                "脆甜多汁 · 礼盒标配 现价 ¥39.9/箱 · 产地山东烟台", "/products/apple.jpg", "/product/1");
        String out = SpaMetaController.applyShareMeta(INDEX_HTML, meta, "http://127.0.0.1:8080");
        assertTrue(out.contains("<meta property=\"og:image\" content=\"http://127.0.0.1:8080/products/apple.jpg\" />"));
        assertTrue(out.contains("<meta property=\"og:type\" content=\"product\" />"));
    }

    @Test
    @DisplayName("拿不到 Host 时不写绝对地址的 og:*，只改标题与描述")
    void withoutOriginSkipsAbsoluteTags() {
        SpaMetaController.Meta meta = new SpaMetaController.Meta(
                "website", "品牌馆 · 认证入驻商家", "已认证入驻的生鲜商家与冷链资质", null, "/brand-hall");
        String out = SpaMetaController.applyShareMeta(INDEX_HTML, meta, "");
        assertTrue(out.contains("<title>品牌馆 · 认证入驻商家</title>"));
        assertFalse(out.contains("og:url"), "没有 origin 就不能拼出半截地址");
        assertFalse(out.contains("og:image"));
    }

    @Test
    @DisplayName("标题里带 $ 与反斜杠不被替换语法吃掉（手工 splice 不受替换语法影响）")
    void dollarAndBackslashInTitleAreLiteral() {
        SpaMetaController.Meta meta = new SpaMetaController.Meta(
                "website", "搜索「a$1\\\\b」 - 鲜达生鲜", "描述", null, "/products");
        String out = SpaMetaController.applyShareMeta(INDEX_HTML, meta, "http://h");
        assertTrue(out.contains("<title>搜索「a$1\\\\b」 - 鲜达生鲜</title>"), out.substring(0, Math.min(out.length(), 260)));
    }

    @Test
    @DisplayName("转发头第一跳：取逗号前第一段，形状不对一律丢弃（防主机头注入投毒 og:url）")
    void firstHopValidates() {
        assertEquals("live.example.com", SpaMetaController.firstHop("live.example.com, internal.sandbox"));
        assertEquals("a.b-c_1", SpaMetaController.firstHop("  a.b-c_1  ,x"));
        assertEquals("", SpaMetaController.firstHop(null));
        assertEquals("", SpaMetaController.firstHop(""));
        assertEquals("", SpaMetaController.firstHop("evil.com/steal"));
        assertEquals("", SpaMetaController.firstHop("a..b"));
        assertEquals("", SpaMetaController.firstHop("<script>"));
        assertEquals("", SpaMetaController.firstHop("a".repeat(254)));
    }

    @Test
    @DisplayName("绝对地址基座：网关把 Host 换成沙箱名时，按 X-Forwarded-Host 拼公网地址")
    void originPrefersForwardedHost() {
        jakarta.servlet.http.HttpServletRequest r = mock(jakarta.servlet.http.HttpServletRequest.class);
        when(r.getHeader("X-Forwarded-Host")).thenReturn("xianda.example.com");
        when(r.getHeader("X-Forwarded-Proto")).thenReturn("https");
        when(r.getHeader("Host")).thenReturn("3000-abcd.e2b.bj7.sandbox.cloudstudio.club");
        assertEquals("https://xianda.example.com", SpaMetaController.origin(r));

        // 转发头被投毒（带斜杠）→ 整段弃用，退回 Host，绝不拼出可被控制的绝对地址
        when(r.getHeader("X-Forwarded-Host")).thenReturn("evil.com/x");
        assertEquals("http://3000-abcd.e2b.bj7.sandbox.cloudstudio.club", SpaMetaController.origin(r));

        when(r.getHeader("X-Forwarded-Host")).thenReturn(null);
        when(r.getHeader("Host")).thenReturn(null);
        assertEquals("", SpaMetaController.origin(r), "拿不到基座就不写 og:url，宁缺毋错");
    }

    @Test
    @DisplayName("盲盒深链的 og:url 保留 ?box=（规范地址要指向那一盒而不是会场列表）")
    void blindBoxUrlKeepsQuery() {
        SpaMetaController.Meta meta = new SpaMetaController.Meta(
                "website", "惜食盲盒 · 临期批次打包低价", "把到期前卖不完的批次打包出售，减少到期报废",
                null, "/blind-box?box=1");
        String out = SpaMetaController.applyShareMeta(INDEX_HTML, meta, "https://h.example");
        assertTrue(out.contains("<meta property=\"og:url\" content=\"https://h.example/blind-box?box=1\" />"), out);
    }

    // ---------- /scan 参数化与 /brand-hall 深链（与镜像 tests/seo_extras_check.cjs 同口径） ----------

    private final com.fresh.mapper.ProductMapper productMapper = mock(com.fresh.mapper.ProductMapper.class);
    private final com.fresh.mapper.MerchantMapper merchantMapper = mock(com.fresh.mapper.MerchantMapper.class);
    private final SpaMetaController controller = new SpaMetaController(productMapper, merchantMapper);

    static {
        // LambdaQueryWrapper 在无 MP 运行时的单测里解析 Product::getStatus 需要 lambda cache，手工初始化
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), Product.class);
    }

    private jakarta.servlet.http.HttpServletRequest req(String path, String... kv) {
        jakarta.servlet.http.HttpServletRequest r = mock(jakarta.servlet.http.HttpServletRequest.class);
        when(r.getRequestURI()).thenReturn(path);
        StringBuilder qs = new StringBuilder();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            when(r.getParameter(kv[i])).thenReturn(kv[i + 1]);
            if (qs.length() > 0) qs.append('&');
            qs.append(kv[i]).append('=').append(kv[i + 1]);
        }
        when(r.getQueryString()).thenReturn(qs.length() > 0 ? qs.toString() : null);
        return r;
    }

    private Product product(long id, String name, String price) {
        Product p = new Product();
        p.setId(id);
        p.setStatus(1);
        p.setName(name);
        p.setSubtitle("脆甜多汁");
        p.setPrice(new BigDecimal(price));
        p.setUnit("箱");
        p.setMainImage("/products/x.jpg");
        return p;
    }

    @Test
    @DisplayName("Luhn 校验：经典样例 79927398713 有效，错位/非数字无效")
    void luhnValidation() {
        assertTrue(SpaMetaController.luhnValid("79927398713"));
        assertFalse(SpaMetaController.luhnValid("79927398714"));
    }

    @Test
    @DisplayName("条码 → 商品号：69 + 8 位编号 + 校验位；非法一律 null（不抛异常）")
    void barcodeParsesProductId() {
        // makeBarcode(3) = 69 + 00000003 + Luhn 位（与镜像 lib/barcode.js 同源）
        assertEquals(3L, SpaMetaController.barcodeProductId("69000000039"));
        assertNull(SpaMetaController.barcodeProductId(null));
        assertNull(SpaMetaController.barcodeProductId(""));
        assertNull(SpaMetaController.barcodeProductId("abc"));
        assertNull(SpaMetaController.barcodeProductId("68000000039"));
        assertNull(SpaMetaController.barcodeProductId("6900000003"));
        assertNull(SpaMetaController.barcodeProductId("690000000399"));
        assertNull(SpaMetaController.barcodeProductId("69000000038"));
    }

    @Test
    @DisplayName("/scan?barcode= 合法且在售 → 商品分享卡，og:url 保留 barcode 参数")
    void scanMetaResolvesProduct() {
        when(productMapper.selectById(3L)).thenReturn(product(3, "丹东 99 草莓 2盒装", "69.90"));
        SpaMetaController.Meta meta = controller.shareMeta(req("/scan", "barcode", "69000000039"), "/scan");
        assertEquals("product", meta.type());
        assertEquals("丹东 99 草莓 2盒装 · 鲜达生鲜", meta.title());
        assertEquals("/scan?barcode=69000000039", meta.url());
        assertEquals("/products/x.jpg", meta.image());
    }

    @Test
    @DisplayName("/scan 条码非法/商品下架 → 通用扫码文案，绝不 5xx")
    void scanMetaFallsBackToGeneric() {
        SpaMetaController.Meta bad = controller.shareMeta(req("/scan", "barcode", "abc"), "/scan");
        assertEquals("扫码购 · 条码查商品", bad.title());
        assertNull(bad.image());

        Product off = product(3, "下架商品", "1.00");
        off.setStatus(0);
        when(productMapper.selectById(3L)).thenReturn(off);
        SpaMetaController.Meta offShelf = controller.shareMeta(req("/scan", "barcode", "69000000039"), "/scan");
        assertEquals("扫码购 · 条码查商品", offShelf.title());
    }

    @Test
    @DisplayName("/brand-hall?shop= 过审商家 → 标题带店名，og:url 保留 shop 参数")
    void brandHallMetaResolvesShop() {
        Merchant m = new Merchant();
        m.setId(1L);
        m.setShopName("优选生鲜旗舰店");
        m.setDescription("产地直供，全程冷链");
        m.setAuditStatus("APPROVED");
        when(merchantMapper.selectById(1L)).thenReturn(m);
        SpaMetaController.Meta meta = controller.shareMeta(req("/brand-hall", "shop", "1"), "/brand-hall");
        assertEquals("品牌馆 · 优选生鲜旗舰店", meta.title());
        assertEquals("优选生鲜旗舰店：产地直供，全程冷链", meta.description());
        assertEquals("/brand-hall?shop=1", meta.url());
    }

    @Test
    @DisplayName("/brand-hall 无 shop/商家不存在/未过审 → 通用文案")
    void brandHallMetaFallsBackToGeneric() {
        assertEquals("品牌馆 · 认证入驻商家", controller.shareMeta(req("/brand-hall"), "/brand-hall").title());
        when(merchantMapper.selectById(9L)).thenReturn(null);
        assertEquals("品牌馆 · 认证入驻商家",
                controller.shareMeta(req("/brand-hall", "shop", "9"), "/brand-hall").title());

        Merchant pending = new Merchant();
        pending.setId(2L);
        pending.setShopName("审核中的店");
        pending.setAuditStatus("PENDING");
        when(merchantMapper.selectById(2L)).thenReturn(pending);
        assertEquals("品牌馆 · 认证入驻商家",
                controller.shareMeta(req("/brand-hall", "shop", "2"), "/brand-hall").title());
    }

    @Test
    @DisplayName("sitemap：公开页 + 在售商品全量，绝对地址；读库挂了只少商品不 5xx")
    void sitemapListsPublicPagesAndProducts() {
        Product a = new Product();
        a.setId(1L);
        Product b = new Product();
        b.setId(3L);
        when(productMapper.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(java.util.List.of(a, b));
        jakarta.servlet.http.HttpServletRequest r = mock(jakarta.servlet.http.HttpServletRequest.class);
        when(r.getHeader("Host")).thenReturn("127.0.0.1:8081");
        String xml = controller.sitemap(r).getBody();
        assertTrue(xml.contains("<loc>http://127.0.0.1:8081/</loc>"), xml);
        assertTrue(xml.contains("<loc>http://127.0.0.1:8081/brand-hall</loc>"), xml);
        assertTrue(xml.contains("<loc>http://127.0.0.1:8081/scan</loc>"), xml);
        assertTrue(xml.contains("<loc>http://127.0.0.1:8081/product/1</loc>"), xml);
        assertTrue(xml.contains("<loc>http://127.0.0.1:8081/product/3</loc>"), xml);

        when(productMapper.selectList(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new RuntimeException("db down"));
        String degraded = controller.sitemap(r).getBody();
        assertTrue(degraded.contains("<loc>http://127.0.0.1:8081/</loc>"));
        assertFalse(degraded.contains("/product/"), "读库失败时不出残缺商品条目");
    }

    @Test
    @DisplayName("robots.txt：Allow / + Disallow /api/ + Sitemap 指路")
    void robotsPointsToSitemap() {
        jakarta.servlet.http.HttpServletRequest r = mock(jakarta.servlet.http.HttpServletRequest.class);
        when(r.getHeader("Host")).thenReturn("127.0.0.1:8081");
        String body = controller.robots(r).getBody();
        assertTrue(body.contains("User-agent: *"));
        assertTrue(body.contains("Disallow: /api/"));
        assertTrue(body.contains("Sitemap: http://127.0.0.1:8081/sitemap.xml"));
    }
}
