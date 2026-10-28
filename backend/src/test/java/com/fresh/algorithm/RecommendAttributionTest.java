package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 推荐成交归因纯函数单元测试（无需数据库与 Spring 容器）。
 */
class RecommendAttributionTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 10, 1, 10, 0);
    private static final Duration WINDOW = Duration.ofDays(7);

    private static RecommendAttribution.Event expose(String source) {
        return new RecommendAttribution.Event(1L, 10L, "EXPOSE", source, T0);
    }

    private static RecommendAttribution.Event click(Long userId, Long productId, String source, LocalDateTime at) {
        return new RecommendAttribution.Event(userId, productId, "CLICK", source, at);
    }

    private static RecommendAttribution.PaidOrder order(Long id, Long userId, String amount,
                                                        LocalDateTime payTime, List<Long> productIds) {
        return new RecommendAttribution.PaidOrder(id, userId, new BigDecimal(amount), payTime, productIds);
    }

    @Test
    @DisplayName("窗口内点击且订单含该商品：整单归因到该推荐位")
    void attributesOrderToClickedRecommendation() {
        var result = RecommendAttribution.summarize(
                List.of(expose("rec:home"), expose("rec:home"), expose("rec:detail"),
                        click(1L, 10L, "rec:home", T0.plusHours(1))),
                List.of(order(100L, 1L, "88.00", T0.plusDays(2), List.of(10L, 11L))),
                WINDOW);

        assertEquals(3, result.exposures());
        assertEquals(1, result.clicks());
        assertEquals(33.33, result.ctr());
        assertEquals(1, result.convertedOrders());
        assertEquals(0, result.recommendGmv().compareTo(new BigDecimal("88.00")));
        assertEquals(100.0, result.gmvShare());
        assertEquals(2, result.rows().size());
        assertEquals("rec:home", result.rows().get(0).source());
        assertEquals(1, result.rows().get(0).orders());
        assertEquals(0, result.rows().get(1).orders());
    }

    @Test
    @DisplayName("点击超窗 / 支付早于点击 / 商品不匹配 / 非推荐位：均不归因")
    void rejectsOutOfWindowAndMismatchedClicks() {
        var result = RecommendAttribution.summarize(
                List.of(
                        click(1L, 10L, "rec:home", T0),                    // 8 天后才支付 → 超窗
                        click(2L, 20L, "rec:detail", T0.plusDays(3)),      // 支付早于点击 → 未来点击不算
                        click(3L, 30L, "rec:cart", T0),                    // 订单里没有 30 → 不匹配
                        click(4L, 40L, "search", T0)),                     // 非推荐位来源
                List.of(
                        order(201L, 1L, "10.00", T0.plusDays(8), List.of(10L)),
                        order(202L, 2L, "20.00", T0.plusDays(1), List.of(20L)),
                        order(203L, 3L, "30.00", T0.plusDays(1), List.of(31L)),
                        order(204L, 4L, "40.00", T0.plusDays(1), List.of(40L))),
                WINDOW);

        assertEquals(0, result.exposures());
        assertEquals(0, result.convertedOrders());
        assertEquals(0.0, result.gmvShare());
        assertEquals(0, result.recommendGmv().compareTo(BigDecimal.ZERO));
        // 分母仍要如实统计：4 笔已支付订单共 100 元
        assertEquals(0, result.totalGmv().compareTo(new BigDecimal("100.00")));
    }

    @Test
    @DisplayName("同一单命中多次推荐点击：只归因最后一次，且不重复计 GMV")
    void usesLastClickWithinWindowAndCountsOnce() {
        var result = RecommendAttribution.summarize(
                List.of(click(1L, 10L, "rec:home", T0),
                        click(1L, 10L, "rec:detail", T0.plusDays(1))),
                List.of(order(301L, 1L, "50.00", T0.plusDays(2), List.of(10L))),
                WINDOW);

        assertEquals(1, result.convertedOrders());
        assertEquals(0, result.recommendGmv().compareTo(new BigDecimal("50.00")));
        assertEquals(1, result.rows().stream().filter(r -> "rec:detail".equals(r.source()) && r.orders() == 1).count());
        assertEquals(0, result.rows().stream().filter(r -> "rec:home".equals(r.source()) && r.orders() > 0).count());
    }

    @Test
    @DisplayName("历史别名来源（recommend/cross/repurchase）计入推荐位")
    void matchesLegacySourceAliases() {
        var result = RecommendAttribution.summarize(
                List.of(expose("recommend:hot"), expose("cart:cross"), expose("repurchase:list"), expose("home")),
                List.of(),
                WINDOW);

        assertEquals(3, result.exposures());
        assertEquals(3, result.rows().size());
    }

    @Test
    @DisplayName("空数据与零分母：返回 0% 而不是 NaN")
    void handlesEmptyInput() {
        var result = RecommendAttribution.summarize(List.of(), List.of(), WINDOW);

        assertEquals(0, result.exposures());
        assertEquals(0.0, result.ctr());
        assertEquals(0.0, result.conversionRate());
        assertEquals(0.0, result.gmvShare());
        assertTrue(Double.isFinite(result.ctr()) && Double.isFinite(result.gmvShare()));
        assertEquals(0, result.rows().size());
    }

    @Test
    @DisplayName("按推荐位排序：GMV 降序，其次点击降序")
    void sortsSourcesByGmvThenClicks() {
        var result = RecommendAttribution.summarize(
                List.of(click(1L, 10L, "rec:home", T0),
                        click(2L, 20L, "rec:detail", T0),
                        click(2L, 20L, "rec:detail", T0.plusHours(1)),
                        expose("rec:cart")),
                List.of(order(401L, 1L, "30.00", T0.plusDays(1), List.of(10L)),
                        order(402L, 2L, "70.00", T0.plusDays(1), List.of(20L))),
                WINDOW);

        assertEquals("rec:detail", result.rows().get(0).source());
        assertEquals("rec:home", result.rows().get(1).source());
        assertEquals("rec:cart", result.rows().get(2).source());
    }
}
