package com.fresh.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    @DisplayName("标题里带 $ 与反斜杠不被替换语法吃掉（quoteReplacement 的用处）")
    void dollarAndBackslashInTitleAreLiteral() {
        SpaMetaController.Meta meta = new SpaMetaController.Meta(
                "website", "搜索「a$1\\\\b」 - 鲜达生鲜", "描述", null, "/products");
        String out = SpaMetaController.applyShareMeta(INDEX_HTML, meta, "http://h");
        assertTrue(out.contains("<title>搜索「a$1\\\\b」 - 鲜达生鲜</title>"), out.substring(0, Math.min(out.length(), 260)));
    }
}
