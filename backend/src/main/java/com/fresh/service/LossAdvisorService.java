package com.fresh.service;

import com.fresh.dto.PricingSuggestionVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 损耗顾问简报（商家侧，创新点）：把智能定价的逐商品建议聚合成「今日可执行损耗行动单」，
 * 量化在险货值、按建议折扣的预计回收与残留损耗风险，直接服务损耗治理闭环的商家侧入口。
 */
@Service
public class LossAdvisorService {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    @Autowired
    private DynamicPricingService dynamicPricingService;

    public Map<String, Object> brief(Long userId) {
        List<PricingSuggestionVO> all = dynamicPricingService.suggestions(userId);
        List<PricingSuggestionVO> risk = new ArrayList<>();
        for (PricingSuggestionVO v : all) {
            if (!"NONE".equals(v.getUrgency())) {
                risk.add(v);
            }
        }

        BigDecimal valueAtRisk = BigDecimal.ZERO;
        BigDecimal expectedRecovery = BigDecimal.ZERO;
        int stockAtRisk = 0;
        List<Map<String, Object>> actions = new ArrayList<>();
        for (PricingSuggestionVO v : risk) {
            int stock = v.getStock() == null ? 0 : v.getStock();
            stockAtRisk += stock;
            BigDecimal price = v.getPrice() == null ? BigDecimal.ZERO : v.getPrice();
            BigDecimal suggestPrice = v.getSuggestPrice() == null ? BigDecimal.ZERO : v.getSuggestPrice();
            valueAtRisk = valueAtRisk.add(price.multiply(BigDecimal.valueOf(stock)));
            // 预计可售 = min(库存, 日均 × 剩余天数)；无动销 = 0（按建议折扣也难回收）
            double avg = v.getAvgDaily();
            long dte = Math.max(1, v.getDaysToExpiry());
            int sellable = avg > 0 ? (int) Math.min(stock, Math.ceil(avg * dte)) : 0;
            expectedRecovery = expectedRecovery.add(suggestPrice.multiply(BigDecimal.valueOf(sellable)));
            if (actions.size() < 5) {
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("productId", v.getProductId());
                a.put("productName", v.getProductName());
                a.put("daysToExpiry", v.getDaysToExpiry());
                a.put("stock", stock);
                a.put("suggestRate", v.getSuggestRate());
                a.put("suggestPrice", round2(v.getSuggestPrice()));
                a.put("urgency", v.getUrgency());
                a.put("reason", v.getReason());
                actions.add(a);
            }
        }
        BigDecimal vat = round2(valueAtRisk);
        BigDecimal rec = round2(expectedRecovery.min(valueAtRisk));
        BigDecimal residual = round2(vat.subtract(rec).max(BigDecimal.ZERO));

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("riskProducts", risk.size());
        totals.put("stockAtRisk", stockAtRisk);
        totals.put("valueAtRisk", vat);
        totals.put("expectedRecovery", rec);
        totals.put("expectedLossWithPlan", residual);

        String summary;
        if (risk.isEmpty()) {
            summary = "今日暂无临期动销风险商品，保持当前定价节奏即可。";
        } else {
            String first = risk.get(0).getProductName();
            summary = "今日 " + risk.size() + " 件商品存在动销风险：在险货值 ¥" + vat.toPlainString()
                    + "，按建议折扣预计可回收 ¥" + rec.toPlainString()
                    + "，仍有 ¥" + residual.toPlainString() + " 存在损耗风险；优先处理「" + first + "」。";
        }

        List<String> tips = new ArrayList<>();
        if (!risk.isEmpty()) {
            PricingSuggestionVO first = risk.get(0);
            tips.add("今日优先：「" + first.getProductName() + "」剩 " + first.getDaysToExpiry()
                    + " 天到期，建议 " + discountZh(first.getSuggestRate()) + "（¥"
                    + round2(first.getSuggestPrice()).toPlainString() + "）");
            long zeroSale = risk.stream().filter(v -> v.getAvgDaily() <= 0).count();
            if (zeroSale > 0) {
                tips.add(zeroSale + " 件商品近 14 天无动销：单靠折扣难以回收，可考虑组合装/菜谱推荐导流");
            }
            tips.add("采纳建议后可在「动态定价」页追踪折扣生效与销量回升，形成损耗治理闭环");
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("summary", summary);
        data.put("totals", totals);
        data.put("actions", actions);
        data.put("tips", tips);
        return data;
    }

    private static BigDecimal round2(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }

    /** 0.75 → 7.5 折；0.8 → 8 折 */
    private static String discountZh(BigDecimal rate) {
        if (rate == null) {
            return "维持原价";
        }
        BigDecimal zhe = rate.multiply(BigDecimal.TEN).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros();
        return zhe.toPlainString() + " 折";
    }
}
