package com.fresh.algorithm;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 损耗机制指标（临期去化率 / 到期报废率）——纯函数，只在真实后端实现。
 *
 * <p>为什么不是"提升度"：提升度按定义需要反事实（同一时段没做闭环会怎样），单店流水只能给出水平值。
 * 本类只算**不需要反事实就能观测**的机制指标：进入临期的批次里，最终卖掉了多少、报废了多少。
 * 闭环的作用点正落在这两个数上，因此它是可检验的口径，而不是一个声称的百分比。</p>
 *
 * <p>临期阈值取 {@link #NEAR_EXPIRY_DAYS}，与 {@link PricingRules} 最外档「临期 7 天内」同一条线，
 * 避免出现两套"什么算临期"。</p>
 */
public final class LossMetrics {

    /** 距到期 ≤ 7 天即视为进入临期，与 PricingRules 的临期最外档一致 */
    public static final int NEAR_EXPIRY_DAYS = 7;

    private LossMetrics() {
    }

    /** 一个批次的量与去向（sold/wasted 由调用方从 order_item_batch / stock_log 聚合好传入） */
    public record Batch(Long batchId, Long productId, Integer quantity, Integer availableQty,
                        LocalDate expiresAt, BigDecimal unitCost, Integer soldQty, Integer wastedQty) {
    }

    /** 分商品指标 */
    public record ProductMetric(Long productId, String productName, int batches, int units, int sold,
                               int wasted, int onHand, double sellThroughRate, double wasteRate,
                               double purchaseValue, double wasteValue) {
    }

    /** 汇总指标；warnings 里放"效期未标注""分母为零"这类必须一起看到的话 */
    public record Summary(int windowDays, LocalDate since, LocalDate today, int inWindowBatches,
                          int units, int sold, int wasted, int onHand,
                          double sellThroughRate, double wasteRate,
                          double purchaseValue, double wasteValue, double wasteValueRate,
                          List<ProductMetric> products, List<String> warnings) {
    }

    public static Summary measure(List<Batch> batches, Map<Long, String> nameOf,
                                  LocalDate today, int days) {
        int window = days > 0 ? Math.min(days, 365) : 30;
        LocalDate since = today.minusDays(window - 1L);
        LocalDate until = today.plusDays(window);
        List<String> warnings = new ArrayList<>();
        Map<Long, int[]> agg = new LinkedHashMap<>();          // productId → units,sold,wasted,onHand,batches
        Map<Long, double[]> money = new LinkedHashMap<>();     // productId → purchaseValue,wasteValue
        int skipped = 0;

        for (Batch b : batches == null ? List.<Batch>of() : batches) {
            if (b == null) {
                continue;
            }
            if (b.expiresAt() == null) {
                skipped++;
                continue;                                       // 无效期就无法判临期，不猜
            }
            // 纳入条件：效期终点落在窗口内（窗口内已到期，或窗口期内将到期）
            // 上界必须有：否则 2027 年才到期的常规库存也会被算进「近 N 天临期」，
            // 分母被远期库存稀释，days=1 也能把整仓算进来（口径失真）
            if (b.expiresAt().isBefore(since) || b.expiresAt().isAfter(until)) {
                continue;
            }
            int units = Math.max(0, b.quantity() == null ? 0 : b.quantity());
            int sold = Math.max(0, b.soldQty() == null ? 0 : b.soldQty());
            int wasted = Math.max(0, b.wastedQty() == null ? 0 : b.wastedQty());
            int onHand = Math.max(0, b.availableQty() == null ? 0 : b.availableQty());
            double cost = b.unitCost() == null ? 0 : b.unitCost().doubleValue();

            int[] a = agg.computeIfAbsent(b.productId(), k -> new int[5]);
            a[0] += units;
            a[1] += sold;
            a[2] += wasted;
            a[3] += onHand;
            a[4] += 1;
            double[] m = money.computeIfAbsent(b.productId(), k -> new double[2]);
            m[0] += units * cost;
            m[1] += wasted * cost;
        }
        if (skipped > 0) {
            warnings.add(skipped + " 个批次未标注效期，已排除（不猜到期日）");
        }

        List<ProductMetric> products = new ArrayList<>();
        int tUnits = 0, tSold = 0, tWasted = 0, tOnHand = 0, tBatches = 0;
        double tPurchase = 0, tWaste = 0;
        for (Map.Entry<Long, int[]> e : agg.entrySet()) {
            int[] a = e.getValue();
            double[] m = money.getOrDefault(e.getKey(), new double[2]);
            products.add(new ProductMetric(e.getKey(),
                    nameOf == null ? "" : nameOf.getOrDefault(e.getKey(), ""),
                    a[4], a[0], a[1], a[2], a[3],
                    rate(a[1], a[1] + a[2]), rate(a[2], a[0]), round2(m[0]), round2(m[1])));
            tUnits += a[0];
            tSold += a[1];
            tWasted += a[2];
            tOnHand += a[3];
            tBatches += a[4];
            tPurchase += m[0];
            tWaste += m[1];
        }
        products.sort((x, y) -> Double.compare(y.wasteValue(), x.wasteValue()));
        if (tUnits > 0 && tPurchase <= 0) {
            // 演示库 product_batch.unit_cost 多为空：货值口径会整体算成 0，
            // 不留痕就会被读成"没有报废损失"
            warnings.add("批次未标注进价（unit_cost），货值口径按 0 计，不代表没有损失");
        }
        if (tSold + tWasted == 0) {
            warnings.add("窗口内没有已结算的售出或报废，去化率无定义（按 0 计，不代表 0% 卖掉）");
        }
        return new Summary(window, since, today, tBatches, tUnits, tSold, tWasted, tOnHand,
                rate(tSold, tSold + tWasted), rate(tWasted, tUnits),
                round2(tPurchase), round2(tWaste), rate2(tWaste, tPurchase), products, warnings);
    }

    /** 售出 ÷（售出 + 报废）：处置结果率，仍在库的不计入分母，避免"还没卖完"被读成"卖掉了" */
    private static double rate(int num, int den) {
        return den <= 0 ? 0 : Math.round(num * 10000.0 / den) / 10000.0;
    }

    private static double rate2(double num, double den) {
        return den <= 0 ? 0 : Math.round(num * 10000.0 / den) / 10000.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
