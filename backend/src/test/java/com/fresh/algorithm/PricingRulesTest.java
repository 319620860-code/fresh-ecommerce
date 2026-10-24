package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 生鲜动态定价规则引擎单元测试。
 *
 * <p>规则已抽取为纯函数（{@link PricingRules}），测试无需数据库与 Spring 容器。</p>
 */
class PricingRulesTest {

    private static final long NO_LIMIT = PricingRules.NO_LIMIT;

    @Test
    @DisplayName("不临期且库存健康：维持原价，紧急度 NONE")
    void keepsOriginalPriceWhenHealthy() {
        PricingRules.Result r = PricingRules.compute(30, 20, 5, 5);
        assertEquals(1.0, r.rate(), 1e-9);
        assertEquals("NONE", PricingRules.urgencyOf(r.rate()));
        assertEquals("", r.reason());
    }

    @Test
    @DisplayName("临期 2 天以内：折扣 0.65 且标注原因")
    void nearExpiryTwoDays() {
        PricingRules.Result r = PricingRules.compute(2, 20, 5, 5);
        assertEquals(0.65, r.rate(), 1e-9);
        assertTrue(r.reason().contains("临期2天"), "依据应包含临期天数，实际=" + r.reason());
        assertEquals("HIGH", PricingRules.urgencyOf(r.rate()));
    }

    @Test
    @DisplayName("临期档位边界：≤2 天 / ≤4 天 / ≤7 天 / >7 天不打折")
    void expiryTierBoundaries() {
        assertEquals(0.65, PricingRules.compute(2, 20, 5, 5).rate(), 1e-9);
        assertEquals(0.75, PricingRules.compute(4, 20, 5, 5).rate(), 1e-9);
        assertEquals(0.85, PricingRules.compute(7, 20, 5, 5).rate(), 1e-9);
        assertEquals(1.00, PricingRules.compute(8, 20, 5, 5).rate(), 1e-9);
    }

    @Test
    @DisplayName("库存积压：可售 ≥90 天额外 -0.30，≥45 天 -0.20")
    void stockOverstockPenalty() {
        PricingRules.Result heavy = PricingRules.compute(30, 90, 1, 1);
        assertTrue(heavy.reason().contains("严重积压"), "依据=" + heavy.reason());
        assertEquals(0.70, heavy.rate(), 1e-9);
        assertEquals(0.80, PricingRules.compute(30, 45, 1, 1).rate(), 1e-9);
    }

    @Test
    @DisplayName("库存紧俏且不临期：恢复原价，不因积压规则误伤")
    void scarceStockKeepsPrice() {
        PricingRules.Result r = PricingRules.compute(30, 3, 10, 10);
        assertEquals(1.0, r.rate(), 1e-9);
        assertTrue(r.reason().contains("库存紧俏"), "依据=" + r.reason());
    }

    @Test
    @DisplayName("动销偏慢：日均显著低于历史水平且库存偏高时额外让利")
    void slowMovingPenalty() {
        PricingRules.Result r = PricingRules.compute(30, 50, 1, 10);
        assertTrue(r.reason().contains("动销偏慢"), "依据=" + r.reason());
        assertEquals(0.72, r.rate(), 1e-9); // 1 - 0.20(库存偏高) - 0.08(动销偏慢)
    }

    @Test
    @DisplayName("折扣下限保护：多重叠加后不低于 5 折")
    void neverBelowMinRate() {
        PricingRules.Result r = PricingRules.compute(1, 200, 0.1, 10);
        assertEquals(PricingRules.MIN_RATE, r.rate(), 1e-9);
    }

    @Test
    @DisplayName("紧急度分档：HIGH / MEDIUM / LOW / NONE")
    void urgencyBuckets() {
        assertEquals("HIGH", PricingRules.urgencyOf(0.60));
        assertEquals("HIGH", PricingRules.urgencyOf(0.65));
        assertEquals("MEDIUM", PricingRules.urgencyOf(0.80));
        assertEquals("LOW", PricingRules.urgencyOf(0.95));
        assertEquals("NONE", PricingRules.urgencyOf(1.0));
    }

    @Test
    @DisplayName("无销量（哨兵值 999）按积压处理，触发清仓折扣")
    void noSalesTreatedAsOverstock() {
        PricingRules.Result r = PricingRules.compute(NO_LIMIT, NO_LIMIT, 0, 0);
        assertEquals(0.70, r.rate(), 1e-9);
        assertTrue(r.reason().contains("严重积压"), "依据=" + r.reason());
    }

    @Test
    @DisplayName("折扣率保留两位小数")
    void rateScale() {
        assertEquals("0.65", PricingRules.scaleRate(0.6512).toPlainString());
    }
}
