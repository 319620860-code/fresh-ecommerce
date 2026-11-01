package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 损耗结构聚合纯函数单测（与镜像 tests/loss_structure_check.cjs 同一批判据）。
 */
class LossReasonsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 1);

    private static LossReasons.LossRow row(Long pid, String bizType, int qty, String code, LocalDate at) {
        return new LossReasons.LossRow(pid, bizType, qty, code, at == null ? null : at.atStartOfDay());
    }

    private static List<LossReasons.LossRow> logs() {
        return List.of(
                row(11L, "EXPIRE", -30, "OVER_ORDER", TODAY.minusDays(2)),
                row(11L, "DAMAGE", -10, "INCOMING_QUALITY", TODAY.minusDays(3)),
                row(12L, "DAMAGE", -5, "STORAGE", TODAY.minusDays(1)),
                row(12L, "EXPIRE", -5, null, TODAY.minusDays(1)),          // 历史无原因
                row(11L, "ORDER_RESERVE", -8, null, TODAY),                 // 非损耗
                row(11L, "EXPIRE", -99, "OVER_ORDER", TODAY.minusDays(200)) // 窗口外
        );
    }

    @Test
    @DisplayName("只统计 DAMAGE/EXPIRE 且落在窗口内，货值按成本折算")
    void filtersAndValues() {
        LossReasons.Structure s = LossReasons.structure(logs(),
                Map.of(11L, 4.0, 12L, 30.0), Map.of(11L, "叶菜", 12L, "冻虾"), TODAY, 30);
        assertEquals(50, s.totalQty());
        assertEquals(460.0, s.totalValue(), 1e-9);
        assertEquals(30, s.windowDays());
    }

    @Test
    @DisplayName("按原因分桶、占比排序，最高者带出改进动作")
    void bucketsAndDominant() {
        LossReasons.Structure s = LossReasons.structure(logs(),
                Map.of(11L, 4.0, 12L, 30.0), Map.of(11L, "叶菜", 12L, "冻虾"), TODAY, 30);
        assertEquals("OVER_ORDER", s.dominantCode());
        assertEquals(60.0, s.dominantShare(), 1e-9);
        assertTrue(s.action().contains("安全库存"), s.action());
        assertEquals("订货过量", s.rows().get(0).label());
    }

    @Test
    @DisplayName("未标注原因单列一档，不混进五类")
    void unrecordedBucket() {
        LossReasons.Structure s = LossReasons.structure(logs(),
                Map.of(11L, 4.0, 12L, 30.0), Map.of(11L, "叶菜", 12L, "冻虾"), TODAY, 30);
        LossReasons.Bucket none = s.rows().stream()
                .filter(b -> LossReasons.UNRECORDED.equals(b.code())).findFirst().orElseThrow();
        assertEquals(5, none.qty());
        assertTrue(none.label().contains("未标注"));
    }

    @Test
    @DisplayName("损耗 Top 商品可定位到名称与数量")
    void topProducts() {
        LossReasons.Structure s = LossReasons.structure(logs(),
                Map.of(11L, 4.0, 12L, 30.0), Map.of(11L, "叶菜", 12L, "冻虾"), TODAY, 30);
        assertEquals("叶菜", s.topProducts().get(0).productName());
        assertEquals(40, s.topProducts().get(0).qty());
    }

    @Test
    @DisplayName("原因码归一化：大小写不敏感、非法返回 null、空返回 null")
    void normalize() {
        assertEquals("STORAGE", LossReasons.normalize("storage"));
        assertEquals("来货质量", LossReasons.label("INCOMING_QUALITY"));
        assertNull(LossReasons.normalize("NOPE"));
        assertNull(LossReasons.normalize(null));
    }

    @Test
    @DisplayName("空窗口与无数据不炸，动作给出「没有报损」的说明")
    void empty() {
        LossReasons.Structure s = LossReasons.structure(List.of(), Map.of(), Map.of(), TODAY, 7);
        assertEquals(0, s.totalQty());
        assertNull(s.dominantCode());
        assertTrue(s.action().contains("没有报损记录"));
        assertEquals(7, s.windowDays());
    }

    @Test
    @DisplayName("流水时间为空时按窗口内处理（历史脏数据不被静默丢弃）")
    void nullCreatedAt() {
        LossReasons.Structure s = LossReasons.structure(
                List.of(new LossReasons.LossRow(11L, "EXPIRE", -3, "CUSTOMER", null)),
                Map.of(11L, 4.0), Map.of(11L, "叶菜"), TODAY, 30);
        assertEquals(3, s.totalQty());
        assertEquals("CUSTOMER", s.dominantCode());
    }
}
