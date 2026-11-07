package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 毛利护栏单元测试（P0-3）。
 *
 * <p>护栏已抽取为纯函数（{@link PriceGuardRules}），测试无需数据库与 Spring 容器。
 * 用例覆盖 doc 验收要求的两条负对照：低于成本必须拒绝、成本上方但毛利不足必须告警。</p>
 */
class PriceGuardRulesTest {

    private static final BigDecimal FLOOR_15 = new BigDecimal("0.15");

    @Test
    @DisplayName("新价低于成本价：命中 PRICE_BELOW_COST（硬拒绝）")
    void belowCostIsRejected() {
        PriceGuardRules.Verdict v = PriceGuardRules.evaluate(
                new BigDecimal("18.00"), new BigDecimal("12.95"), FLOOR_15);
        assertEquals(PriceGuardRules.PRICE_BELOW_COST, v.code());
        assertTrue(v.message().contains("低于成本价"), "说明应包含原因，实际=" + v.message());
    }

    @Test
    @DisplayName("成本价 ≤ 新价 < 成本×1.15：命中 MARGIN_BELOW_FLOOR（告警放行）")
    void belowMarginFloorWarns() {
        // 成本 18.00 × 1.15 = 20.70，新价 19.90 高于成本但毛利不足
        PriceGuardRules.Verdict v = PriceGuardRules.evaluate(
                new BigDecimal("18.00"), new BigDecimal("19.90"), FLOOR_15);
        assertEquals(PriceGuardRules.MARGIN_BELOW_FLOOR, v.code());
        assertTrue(v.message().contains("20.70"), "说明应给出允许最低价，实际=" + v.message());
    }

    @Test
    @DisplayName("正好等于毛利下限：放行（边界值不得误伤）")
    void exactlyAtFloorPasses() {
        assertNull(PriceGuardRules.evaluate(new BigDecimal("18.00"), new BigDecimal("20.70"), FLOOR_15));
    }

    @Test
    @DisplayName("成本为空（未采购入库）：护栏不生效")
    void nullCostSkipsGuard() {
        assertNull(PriceGuardRules.evaluate(null, new BigDecimal("9.90"), FLOOR_15));
    }

    @Test
    @DisplayName("毛利下限为 0：只拦低于成本，等于成本放行")
    void zeroFloorOnlyBlocksBelowCost() {
        assertNull(PriceGuardRules.evaluate(new BigDecimal("18.00"), new BigDecimal("18.00"), BigDecimal.ZERO));
        assertEquals(PriceGuardRules.PRICE_BELOW_COST, PriceGuardRules.evaluate(
                new BigDecimal("18.00"), new BigDecimal("17.99"), BigDecimal.ZERO).code());
    }
}
