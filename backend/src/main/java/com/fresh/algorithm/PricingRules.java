package com.fresh.algorithm;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 生鲜动态定价规则引擎。
 *
 * <p>纯函数、无外部依赖，便于单元测试（见 {@code PricingRulesTest}）。
 * 定价依据三要素：</p>
 * <ol>
 *   <li><b>临期紧迫度</b>——距到期天数越近，折扣越大（生鲜易损耗）；</li>
 *   <li><b>库存周转</b>——按可售天数判断是否积压；</li>
 *   <li><b>动销热度</b>——日均销量显著低于历史水平则额外让利。</li>
 * </ol>
 */
public final class PricingRules {

    /** 最低折扣率（5 折），避免亏本清仓 */
    public static final double MIN_RATE = 0.50;

    /** 无到期日 / 无销量时的哨兵值：视为「不急」 */
    public static final long NO_LIMIT = 999L;

    private PricingRules() {
    }

    /** 定价结果：建议折扣率 + 依据说明 */
    public record Result(double rate, String reason) {
    }

    /**
     * 计算建议折扣率。
     *
     * @param daysToExpiry   距到期天数（无到期日传 {@link #NO_LIMIT}）
     * @param daysToStockout 按近 14 天日均估算的可售天数（无销量传 {@link #NO_LIMIT}）
     * @param avgDaily       近 14 天日均销量
     * @param avgAll         更长周期日均销量（用于判断动销是否偏慢）
     * @return 折扣率（0.50~1.00）与中文依据
     */
    public static Result compute(long daysToExpiry, double daysToStockout, double avgDaily, double avgAll) {
        double rate = 1.0;
        List<String> reasons = new ArrayList<>();

        // 1) 临期紧迫度
        if (daysToExpiry <= 2) {
            rate -= 0.35;
            reasons.add("临期" + daysToExpiry + "天");
        } else if (daysToExpiry <= 4) {
            rate -= 0.25;
            reasons.add("临期" + daysToExpiry + "天");
        } else if (daysToExpiry <= 7) {
            rate -= 0.15;
            reasons.add("临期7天内");
        }

        // 2) 库存积压
        if (daysToStockout >= 90) {
            rate -= 0.30;
            reasons.add("严重积压(可售" + (int) daysToStockout + "天)");
        } else if (daysToStockout >= 45) {
            rate -= 0.20;
            reasons.add("库存偏高");
        }

        // 3) 动销偏慢
        if (avgDaily > 0 && avgAll > 0 && avgDaily < avgAll * 0.5 && daysToStockout > 30) {
            rate -= 0.08;
            reasons.add("动销偏慢");
        }

        // 库存紧俏且不临期 → 不降价（避免把好卖的货打折卖光）
        if (daysToStockout < 7 && daysToExpiry > 7) {
            rate = 1.0;
            reasons.clear();
            reasons.add("库存紧俏，维持原价");
        }

        if (rate < MIN_RATE) {
            rate = MIN_RATE;
        }
        return new Result(rate, String.join(" + ", reasons));
    }

    /** 紧急度：≤0.65 HIGH / ≤0.80 MEDIUM / <1.0 LOW / =1.0 NONE（无需调价） */
    public static String urgencyOf(double rate) {
        if (rate <= 0.65) {
            return "HIGH";
        }
        if (rate <= 0.80) {
            return "MEDIUM";
        }
        if (rate < 1.0) {
            return "LOW";
        }
        return "NONE";
    }

    /** 折扣率保留两位小数 */
    public static BigDecimal scaleRate(double rate) {
        return BigDecimal.valueOf(rate).setScale(2, RoundingMode.HALF_UP);
    }
}
