package com.fresh.algorithm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 供应商履约评分（损耗治理的「反哺上游」一环）。
 *
 * <p>竞品口径：退货率/货损率纳入供应商评分，超标者减少订单占比。此前采购退货
 * （{@code purchase_order.returned_qty}）与批次过期量都只记录不消费，补货推荐只看
 * 「历史合作次数」，一家总是发烂货的供应商照样被优先推荐。</p>
 *
 * <p>与演示镜像 {@code web-preview/lib/supplier-score.js} 同一套纯函数口径：
 * 分母统一用采购总量，退货率权重 60%、损耗率权重 40%，任一比率超过 10% 标记需关注。
 * 损耗量两侧都取「过期未售量」这一可复现定义——Java 用批次（{@code expiresAt} 已过仍有
 * {@code availableQty}），镜像用采购单剩余量，因为 Java 的 EXPIRE 流水不带 batchId、
 * 无法回溯供应商，各算各的会让同名指标含义不同。</p>
 */
public final class SupplierScore {

    /** 退货率权重：到货就不行比卖不掉更伤，占 60% */
    public static final double RETURN_WEIGHT = 0.6;
    /** 损耗率权重 */
    public static final double LOSS_WEIGHT = 0.4;
    /** 观察线：任一比率超过该值即标记需关注（建议减少订单占比） */
    public static final double WATCH_RATE = 0.1;

    private SupplierScore() {
    }

    /** 一个供应商的聚合原始量 */
    public record Raw(int purchaseCount, int purchaseQty, int returnedQty, int lossQty) {
    }

    /** 评分结果行（VO 直接复用） */
    public record Row(Long supplierId, String supplierName, int purchaseCount, int purchaseQty,
                      int returnedQty, int lossQty, double returnRate, double lossRate,
                      Double score, String grade, boolean watch, boolean noData) {

        /**
         * 是否值得优先推荐：无数据不加分也不否决（新供应商没有负面记录，与镜像
         * supplier-score.js#recommendable 同口径）；被标记需关注或 D 级则降权。
         */
        public boolean recommendable() {
            return noData || (!watch && !"D".equals(grade));
        }

        /** 超标提示（正常返回 null，避免前端塞空串） */
        public String warning() {
            if (noData) {
                return null;
            }
            List<String> bits = new ArrayList<>();
            if (returnRate > WATCH_RATE) {
                bits.add("历史退货率 " + percent(returnRate));
            }
            if (lossRate > WATCH_RATE) {
                bits.add("到货后过期未售率 " + percent(lossRate));
            }
            if (bits.isEmpty()) {
                return null;
            }
            return (supplierName == null ? "该供应商" : supplierName) + String.join("、", bits)
                    + "，评分 " + score + "（" + grade + "），建议减少订单占比或改选供应商";
        }

        private static String percent(double v) {
            return String.format("%.1f%%", v * 100);
        }
    }

    /**
     * 按供应商聚合评分。
     *
     * @param raws      supplierId → 聚合量（调用方负责从采购单/批次算好）
     * @param names     supplierId → 供应商名称（含未合作过的，用于补 N 级空行）
     * @return 按评分升序（最差的在前，便于运营先看问题户）
     */
    public static List<Row> scorecard(Map<Long, Raw> raws, Map<Long, String> names) {
        List<Row> out = new ArrayList<>();
        for (Map.Entry<Long, Raw> e : (raws == null ? Map.<Long, Raw>of() : raws).entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                continue;
            }
            Raw r = e.getValue();
            int base = Math.max(0, r.purchaseQty());
            double returnRate = base > 0 ? clamp01((double) Math.max(0, r.returnedQty()) / base) : 0;
            double lossRate = base > 0 ? clamp01((double) Math.max(0, r.lossQty()) / base) : 0;
            double penalty = (returnRate * RETURN_WEIGHT + lossRate * LOSS_WEIGHT) * 100;
            double score = Math.max(0, Math.min(100, Math.round((100 - penalty) * 10) / 10.0));
            out.add(new Row(e.getKey(), names == null ? null : names.get(e.getKey()),
                    Math.max(0, r.purchaseCount()), base, Math.max(0, r.returnedQty()), Math.max(0, r.lossQty()),
                    returnRate, lossRate, score, gradeOf(score),
                    returnRate > WATCH_RATE || lossRate > WATCH_RATE, false));
        }
        for (Map.Entry<Long, String> e : (names == null ? Map.<Long, String>of() : names).entrySet()) {
            if (e.getKey() == null || (raws != null && raws.containsKey(e.getKey()))) {
                continue;
            }
            // 从未合作过的供应商也列出（0 单、无评分依据），避免"新供应商一上来就被判 100 分"
            out.add(new Row(e.getKey(), e.getValue(), 0, 0, 0, 0, 0, 0, null, "N", false, true));
        }
        out.sort((a, b) -> {
            double sa = a.score() == null ? 101 : a.score();
            double sb = b.score() == null ? 101 : b.score();
            int c = Double.compare(sa, sb);
            return c != 0 ? c : Long.compare(a.supplierId(), b.supplierId());
        });
        return out;
    }

    /** 等级：A≥90 / B≥75 / C≥60 / D<60 */
    public static String gradeOf(double score) {
        if (score >= 90) {
            return "A";
        }
        if (score >= 75) {
            return "B";
        }
        if (score >= 60) {
            return "C";
        }
        return "D";
    }

    private static double clamp01(double v) {
        if (Double.isNaN(v) || v < 0) {
            return 0;
        }
        return Math.min(1, v);
    }

    /** 空聚合表（调用方无数据时用） */
    public static Map<Long, Raw> emptyRaws() {
        return new LinkedHashMap<>();
    }
}
