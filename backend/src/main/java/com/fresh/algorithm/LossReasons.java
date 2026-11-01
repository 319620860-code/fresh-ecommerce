package com.fresh.algorithm;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 报损原因枚举与损耗结构聚合（对标竞品：报损选原因 → 出损耗结构表 → 决定改哪一环）。
 *
 * <p>此前报损原因只有自由文本 remark，能统计"损耗了多少"，出不了"损耗为什么发生"，
 * 损耗治理闭环停在统计层。竞品口径是：订货过量占大头就改订货参数，来货质量占大头就找供应商
 * （并回流到供应商评分），陈列滞销占大头就调动线或提前折扣清仓。</p>
 *
 * <p>与演示镜像 {@code web-preview/lib/domain.js} 的 LOSS_REASONS / lossStructure 同口径。</p>
 */
public final class LossReasons {

    /** 原因码 → 中文名 + 该改哪一环的动作 */
    private static final Map<String, String[]> CATALOG = new LinkedHashMap<>();

    static {
        CATALOG.put("INCOMING_QUALITY", new String[]{"来货质量",
                "退货并计入供应商评分，要求到货提供采收时间与预冷记录"});
        CATALOG.put("STORAGE", new String[]{"仓储问题",
                "检查冷柜温度与堆码，必要时走温控异常上报通道"});
        CATALOG.put("SLOW_SHELF", new String[]{"陈列滞销",
                "调整陈列动线并提前进入临期折扣清仓"});
        CATALOG.put("OVER_ORDER", new String[]{"订货过量",
                "下调该 SKU 安全库存与补货量，复核补货建议"});
        CATALOG.put("CUSTOMER", new String[]{"顾客损耗",
                "加强拣货与包装防护，复核客诉定责"});
    }

    /** 未标注原因（历史流水 / 系统自动报废）单列，避免把脏数据混进五类带偏结论 */
    public static final String UNRECORDED = "UNRECORDED";

    private LossReasons() {
    }

    /** 归一化原因码：大小写不敏感；非法值返回 null（调用方据此拒绝或归入未标注） */
    public static String normalize(String code) {
        if (code == null) {
            return null;
        }
        String key = code.trim().toUpperCase();
        return CATALOG.containsKey(key) ? key : null;
    }

    public static String label(String code) {
        String key = normalize(code);
        return key == null ? null : CATALOG.get(key)[0];
    }

    public static Map<String, String[]> catalog() {
        return CATALOG;
    }

    /** 一条损耗流水（由调用方从 stock_log 映射而来，保持本类为纯函数） */
    public record LossRow(Long productId, String bizType, Integer changeQty, String reasonCode,
                          LocalDateTime createdAt) {
    }

    /** 一个原因桶的聚合结果 */
    public record Bucket(String code, String label, String action, int qty, double value, double share) {
    }

    /** 按商品聚合的损耗 Top 行 */
    public record ProductLoss(Long productId, String productName, int qty, double value) {
    }

    /** 损耗结构表 */
    public record Structure(int windowDays, int totalQty, double totalValue, List<Bucket> rows,
                            List<ProductLoss> topProducts, String dominantCode, double dominantShare,
                            String action) {
    }

    /**
     * 损耗结构聚合。
     *
     * @param logs      本店库存流水（只取 DAMAGE/EXPIRE，且落在窗口内）
     * @param costOf    商品 → 成本价（用于折算货值；缺失按 0 计，不猜价）
     * @param nameOf    商品 → 名称
     * @param today     窗口右端（含）
     * @param days      统计窗口天数，非正数按 30 天
     */
    public static Structure structure(List<LossRow> logs, Map<Long, Double> costOf,
                                      Map<Long, String> nameOf, LocalDate today, int days) {
        int window = days > 0 ? days : 30;
        LocalDate since = today.minusDays(window - 1L);
        Map<String, int[]> qtyBy = new LinkedHashMap<>();
        Map<String, double[]> valBy = new LinkedHashMap<>();
        Map<Long, int[]> prodQty = new LinkedHashMap<>();
        Map<Long, double[]> prodVal = new LinkedHashMap<>();
        for (String key : CATALOG.keySet()) {
            qtyBy.put(key, new int[1]);
            valBy.put(key, new double[1]);
        }
        qtyBy.put(UNRECORDED, new int[1]);
        valBy.put(UNRECORDED, new double[1]);

        int totalQty = 0;
        double totalValue = 0;
        for (LossRow l : logs == null ? List.<LossRow>of() : logs) {
            if (l == null || !("DAMAGE".equals(l.bizType()) || "EXPIRE".equals(l.bizType()))) {
                continue;
            }
            LocalDateTime at = l.createdAt();
            if (at != null && at.toLocalDate().isBefore(since)) {
                continue;
            }
            int qty = Math.abs(l.changeQty() == null ? 0 : l.changeQty());
            if (qty <= 0) {
                continue;
            }
            String code = normalize(l.reasonCode()) == null ? UNRECORDED : normalize(l.reasonCode());
            double unit = costOf == null ? 0 : costOf.getOrDefault(l.productId(), 0.0);
            double value = round2(qty * unit);
            qtyBy.get(code)[0] += qty;
            valBy.get(code)[0] += value;
            prodQty.computeIfAbsent(l.productId(), k -> new int[1])[0] += qty;
            prodVal.computeIfAbsent(l.productId(), k -> new double[1])[0] += value;
            totalQty += qty;
            totalValue = round2(totalValue + value);
        }

        List<Bucket> rows = new ArrayList<>();
        for (Map.Entry<String, int[]> e : qtyBy.entrySet()) {
            int qty = e.getValue()[0];
            if (qty <= 0) {
                continue;
            }
            double value = round2(valBy.get(e.getKey())[0]);
            String label = UNRECORDED.equals(e.getKey()) ? "未标注原因" : CATALOG.get(e.getKey())[0];
            String action = UNRECORDED.equals(e.getKey())
                    ? "补录原因后才能定位该改哪一环" : CATALOG.get(e.getKey())[1];
            rows.add(new Bucket(e.getKey(), label, action, qty, value,
                    totalQty > 0 ? round1(qty * 100.0 / totalQty) : 0));
        }
        rows.sort(Comparator.comparingInt(Bucket::qty).reversed());

        List<ProductLoss> top = new ArrayList<>();
        for (Map.Entry<Long, int[]> e : prodQty.entrySet()) {
            top.add(new ProductLoss(e.getKey(),
                    nameOf == null ? null : nameOf.get(e.getKey()),
                    e.getValue()[0], round2(prodVal.get(e.getKey())[0])));
        }
        top.sort(Comparator.comparingInt(ProductLoss::qty).reversed());
        List<ProductLoss> top5 = top.size() > 5 ? top.subList(0, 5) : top;

        Bucket dominant = rows.isEmpty() ? null : rows.get(0);
        return new Structure(window, totalQty, totalValue, rows, top5,
                dominant == null ? null : dominant.code(),
                dominant == null ? 0 : dominant.share(),
                dominant == null ? "窗口内没有报损记录" : dominant.action());
    }

    private static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
