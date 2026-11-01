package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 供应商履约评分纯函数单测（与镜像 tests/supplier_scorecard_check.cjs 同一批判据）。
 */
class SupplierScoreTest {

    private static Map<Long, SupplierScore.Raw> raws() {
        Map<Long, SupplierScore.Raw> m = new LinkedHashMap<>();
        m.put(1L, new SupplierScore.Raw(2, 200, 3, 4));    // 退货 1.5% 损耗 2%
        m.put(2L, new SupplierScore.Raw(1, 200, 40, 30));  // 退货 20% 损耗 15%
        return m;
    }

    private static Map<Long, String> names() {
        Map<Long, String> n = new LinkedHashMap<>();
        n.put(1L, "好供应商");
        n.put(2L, "差供应商");
        n.put(3L, "没合作过");
        return n;
    }

    @Test
    @DisplayName("退货率与损耗率按采购总量聚合，权重为 60%/40%")
    void ratesAndWeight() {
        List<SupplierScore.Row> card = SupplierScore.scorecard(raws(), names());
        SupplierScore.Row good = card.stream().filter(r -> r.supplierId() == 1L).findFirst().orElseThrow();
        SupplierScore.Row bad = card.stream().filter(r -> r.supplierId() == 2L).findFirst().orElseThrow();
        assertEquals(0.015, good.returnRate(), 1e-9);
        assertEquals(0.02, good.lossRate(), 1e-9);
        // 100 - (20%*0.6 + 15%*0.4)*100 = 82
        assertEquals(82.0, bad.score(), 1e-9);
        assertEquals("B", bad.grade());
    }

    @Test
    @DisplayName("超观察线的供应商被标记需关注，正常的不会")
    void watchFlag() {
        List<SupplierScore.Row> card = SupplierScore.scorecard(raws(), names());
        SupplierScore.Row bad = card.stream().filter(r -> r.supplierId() == 2L).findFirst().orElseThrow();
        SupplierScore.Row good = card.stream().filter(r -> r.supplierId() == 1L).findFirst().orElseThrow();
        assertTrue(bad.watch());
        assertFalse(bad.recommendable());
        assertFalse(good.watch());
        assertTrue(good.recommendable());
    }

    @Test
    @DisplayName("未合作过的供应商不评分（grade=N），不冒充 100 分")
    void noDataSupplier() {
        SupplierScore.Row none = SupplierScore.scorecard(raws(), names()).stream()
                .filter(r -> r.supplierId() == 3L).findFirst().orElseThrow();
        assertNull(none.score());
        assertEquals("N", none.grade());
        assertTrue(none.noData());
        assertTrue(none.recommendable(), "无数据不否决，否则新供应商永远进不来");
    }

    @Test
    @DisplayName("排序把问题供应商排在最前，便于运营先看")
    void worstFirst() {
        List<SupplierScore.Row> card = SupplierScore.scorecard(raws(), names());
        assertEquals(2L, card.get(0).supplierId());
        assertEquals(1L, card.get(1).supplierId());
        assertEquals(3L, card.get(2).supplierId());
    }

    @Test
    @DisplayName("提示文案只在超标时给出，且带比率与评分")
    void warningText() {
        List<SupplierScore.Row> card = SupplierScore.scorecard(raws(), names());
        SupplierScore.Row bad = card.stream().filter(r -> r.supplierId() == 2L).findFirst().orElseThrow();
        SupplierScore.Row good = card.stream().filter(r -> r.supplierId() == 1L).findFirst().orElseThrow();
        assertNotNull(bad.warning());
        assertTrue(bad.warning().contains("20.0%"), bad.warning());
        assertTrue(bad.warning().contains("减少订单占比"), bad.warning());
        assertNull(good.warning());
    }

    @Test
    @DisplayName("脏数据不炸：空量、负数、比率越界都收敛到合法区间")
    void dirtyInput() {
        Map<Long, SupplierScore.Raw> dirty = new LinkedHashMap<>();
        dirty.put(7L, new SupplierScore.Raw(1, 0, 5, 5));      // 分母 0
        dirty.put(8L, new SupplierScore.Raw(1, 10, 30, -5));   // 退货超采购量、损耗为负
        List<SupplierScore.Row> card = SupplierScore.scorecard(dirty, Map.of());
        assertEquals(0.0, card.stream().filter(r -> r.supplierId() == 7L).findFirst().orElseThrow().returnRate(), 1e-9);
        SupplierScore.Row r8 = card.stream().filter(r -> r.supplierId() == 8L).findFirst().orElseThrow();
        assertEquals(1.0, r8.returnRate(), 1e-9);
        assertEquals(0.0, r8.lossRate(), 1e-9);
        assertTrue(r8.score() >= 0 && r8.score() <= 100);
    }

    @Test
    @DisplayName("等级分档边界：90/75/60")
    void gradeBands() {
        assertEquals("A", SupplierScore.gradeOf(90));
        assertEquals("B", SupplierScore.gradeOf(89.9));
        assertEquals("B", SupplierScore.gradeOf(75));
        assertEquals("C", SupplierScore.gradeOf(74.9));
        assertEquals("C", SupplierScore.gradeOf(60));
        assertEquals("D", SupplierScore.gradeOf(59.9));
    }
}
