package com.fresh.algorithm;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 毛利护栏规则（P0-3）。
 *
 * <p>纯函数、无外部依赖，便于单元测试（见 {@code PriceGuardRulesTest}）。判定口径：</p>
 * <ol>
 *   <li>新售价 &lt; 成本价 → {@link #PRICE_BELOW_COST}（硬拒绝，不落库、不写审计）；</li>
 *   <li>成本价 ≤ 新售价 &lt; 成本价 × (1 + 毛利率下限) → {@link #MARGIN_BELOW_FLOOR}（保存成功但返回告警）；</li>
 *   <li>其余放行；成本价为空或非法（≤0）时护栏不生效（尚未采购入库，无法计算毛利）。</li>
 * </ol>
 */
public final class PriceGuardRules {

    /** 新售价低于成本价：硬拒绝 */
    public static final String PRICE_BELOW_COST = "PRICE_BELOW_COST";

    /** 新售价高于成本但毛利低于下限：告警放行 */
    public static final String MARGIN_BELOW_FLOOR = "MARGIN_BELOW_FLOOR";

    private PriceGuardRules() {
    }

    /** 护栏判定结果：告警码 + 可直接展示的中文说明 */
    public record Verdict(String code, String message) {
    }

    /**
     * 计算毛利护栏结论。
     *
     * @param costPrice   商品移动加权平均成本价（null 表示尚未采购入库）
     * @param newPrice    本次提交的新售价
     * @param marginFloor 毛利下限（0.15 表示 15%）；null 或负数按 0 处理
     * @return null 表示放行；否则返回拒绝/告警码与说明
     */
    public static Verdict evaluate(BigDecimal costPrice, BigDecimal newPrice, BigDecimal marginFloor) {
        if (costPrice == null || newPrice == null || costPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        BigDecimal floor = (marginFloor == null || marginFloor.compareTo(BigDecimal.ZERO) < 0)
                ? BigDecimal.ZERO : marginFloor;
        BigDecimal minAllowed = costPrice.multiply(BigDecimal.ONE.add(floor))
                .setScale(2, RoundingMode.HALF_UP);

        if (newPrice.compareTo(costPrice) < 0) {
            return new Verdict(PRICE_BELOW_COST,
                    PRICE_BELOW_COST + "：新售价 " + money(newPrice) + " 低于成本价 " + money(costPrice)
                            + "，已拒绝本次改价（毛利下限 " + percent(floor)
                            + "，允许最低价 " + money(minAllowed) + "）");
        }
        if (newPrice.compareTo(minAllowed) < 0) {
            return new Verdict(MARGIN_BELOW_FLOOR,
                    MARGIN_BELOW_FLOOR + "：新售价 " + money(newPrice) + " 低于成本价 " + money(costPrice)
                            + " × (1 + " + percent(floor) + ") = " + money(minAllowed)
                            + "，毛利不足，请确认后再保存");
        }
        return null;
    }

    private static String money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String percent(BigDecimal v) {
        return v.multiply(new BigDecimal("100")).stripTrailingZeros().toPlainString() + "%";
    }
}
