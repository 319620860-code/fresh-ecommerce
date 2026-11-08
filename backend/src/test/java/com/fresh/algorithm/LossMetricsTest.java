package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 损耗机制指标的**真值夹具**测试：批次数量、售出、报废都是测试里构造出来的，
 * 期望值由构造时埋进去的数手算得到。测的是"口径算得对"，不是"闭环效果好不好"。
 *
 * <p>本指标刻意只落真实后端：Node 演示镜像没有批次台账，算出来的是编出来的数。
 * 它是写在论文正文里的可计量口径证据（接口 + 真值测试），不上台演示。</p>
 */
class LossMetricsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 3);

    private LossMetrics.Batch b(Long id, Long productId, int units, int onHand, LocalDate expiresAt,
                                String cost, int sold, int wasted) {
        return new LossMetrics.Batch(id, productId, units, onHand, expiresAt,
                new BigDecimal(cost), sold, wasted);
    }

    private List<LossMetrics.Batch> fixture() {
        return List.of(
                // 菠菜：已到期批次 100 件，卖掉 80、报废 20，成本 5 → 报废货值 100
                b(1L, 12L, 100, 0, TODAY.minusDays(1), "5.00", 80, 20),
                // 菠菜：临期批次 50 件全部卖掉，成本 10
                b(2L, 12L, 50, 0, TODAY.plusDays(3), "10.00", 50, 0),
                // 草莓：40 件卖掉 10、报废 10、在库 20，成本 2 → 报废货值 20
                b(3L, 3L, 40, 20, TODAY.plusDays(30), "2.00", 10, 10),
                // 无效期：必须被排除并留话，不允许猜到期日
                b(4L, 3L, 999, 999, null, "3.00", 999, 999),
                // 窗口外（30 天窗口，40 天前已到期）：不得混进本期
                b(5L, 12L, 60, 0, TODAY.minusDays(40), "5.00", 60, 0)
        );
    }

    @Test
    @DisplayName("汇总口径：去化率=售出/(售出+报废)，报废率=报废/到货，均在库不计分母")
    void totals() {
        LossMetrics.Summary s = LossMetrics.measure(fixture(),
                Map.of(12L, "有机菠菜 300g", 3L, "丹东 99 草莓 2盒装"), TODAY, 30);

        assertEquals(3, s.inWindowBatches(), "无效期与窗口外的批次都该被排除");
        assertEquals(190, s.units());
        assertEquals(140, s.sold());
        assertEquals(30, s.wasted());
        assertEquals(20, s.onHand());
        assertEquals(0.8235, s.sellThroughRate(), 1e-9, "140/170");
        assertEquals(0.1579, s.wasteRate(), 1e-9, "30/190");
        assertEquals(1080.00, s.purchaseValue(), 1e-9);
        assertEquals(120.00, s.wasteValue(), 1e-9);
        assertEquals(0.1111, s.wasteValueRate(), 1e-9, "120/1080");
    }

    @Test
    @DisplayName("分商品聚合与排序：按报废货值降序，菠菜两批合并")
    void perProduct() {
        LossMetrics.Summary s = LossMetrics.measure(fixture(),
                Map.of(12L, "有机菠菜 300g", 3L, "丹东 99 草莓 2盒装"), TODAY, 30);

        assertEquals(2, s.products().size());
        LossMetrics.ProductMetric first = s.products().get(0);
        assertEquals(12L, first.productId());
        assertEquals("有机菠菜 300g", first.productName());
        assertEquals(2, first.batches());
        assertEquals(150, first.units());
        assertEquals(0.8667, first.sellThroughRate(), 1e-9, "130/150");
        assertEquals(0.1333, first.wasteRate(), 1e-9, "20/150");
        assertEquals(100.00, first.wasteValue(), 1e-9);

        LossMetrics.ProductMetric second = s.products().get(1);
        assertEquals(3L, second.productId());
        assertEquals(0.5, second.sellThroughRate(), 1e-9, "10/20");
        assertEquals(0.25, second.wasteRate(), 1e-9, "10/40");
    }

    @Test
    @DisplayName("边界：全空流水不得炸，且必须留「去化率无定义」的话")
    void emptyIsNotZeroPercent() {
        LossMetrics.Summary s = LossMetrics.measure(List.of(), Map.of(), TODAY, 30);
        assertEquals(0, s.units());
        assertEquals(0.0, s.sellThroughRate(), 1e-9);
        assertTrue(s.warnings().stream().anyMatch(w -> w.contains("无定义")),
                "分母为零时必须说明 0 不等于 0% 卖掉：" + s.warnings());
    }

    @Test
    @DisplayName("未标注效期必须留痕，不能静默丢批次")
    void missingExpiryWarns() {
        LossMetrics.Summary s = LossMetrics.measure(fixture(), Map.of(), TODAY, 30);
        assertTrue(s.warnings().stream().anyMatch(w -> w.contains("未标注效期")),
                "warnings 里应留痕未标注效期的批次数：" + s.warnings());
    }

    @Test
    @DisplayName("进价缺失时货值口径必须留痕，不能让 0 被读成「没有损失」")
    void missingCostWarns() {
        List<LossMetrics.Batch> noCost = List.of(
                new LossMetrics.Batch(9L, 12L, 100, 0, TODAY.minusDays(1), null, 60, 40));
        LossMetrics.Summary s = LossMetrics.measure(noCost, Map.of(), TODAY, 30);
        assertEquals(0.0, s.purchaseValue(), 1e-9);
        assertEquals(0.0, s.wasteValue(), 1e-9);
        assertEquals(0.4, s.wasteRate(), 1e-9, "件数口径仍然算得出来：40/100");
        assertTrue(s.warnings().stream().anyMatch(w -> w.contains("未标注进价")),
                "货值为 0 时必须说明原因：" + s.warnings());
    }

    @Test
    @DisplayName("窗口上界：远期库存不得混进「近 N 天临期」的分母")
    void windowUpperBound() {
        List<LossMetrics.Batch> batches = List.of(
                // 400 天后才到期：常规库存，不属于本期临期，必须排除
                b(6L, 12L, 100, 100, TODAY.plusDays(400), "5.00", 0, 0),
                // 明天到期：1 天窗口内，必须纳入
                b(7L, 12L, 100, 100, TODAY.plusDays(1), "5.00", 0, 0));
        LossMetrics.Summary s = LossMetrics.measure(batches, Map.of(), TODAY, 1);
        assertEquals(1, s.inWindowBatches(), "远期批次不能进近 1 天临期窗口");
        assertEquals(100, s.units(), "分母只算窗口内批次，不能被远期库存稀释");
    }

    @Test
    @DisplayName("临期阈值与定价规则同一条线（7 天），不得各写一套")
    void thresholdShared() {
        assertEquals(7, LossMetrics.NEAR_EXPIRY_DAYS);
    }
}
