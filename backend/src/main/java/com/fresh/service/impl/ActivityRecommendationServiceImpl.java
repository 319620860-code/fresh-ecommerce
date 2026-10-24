package com.fresh.service.impl;

import com.fresh.algorithm.PricingRules;
import com.fresh.common.BizException;
import com.fresh.dto.ActivityRecommendationVO;
import com.fresh.dto.SalesForecastVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.entity.SalesDaily;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.service.ActivityRecommendationService;
import com.fresh.service.SalesForecastService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能活动推荐引擎实现。
 *
 * <h2>自动计算链路（数据输入 → 计算规则 → 输出结构）</h2>
 *
 * <h3>一、数据输入（均为系统已沉淀数据，无需商家手填）</h3>
 * <ol>
 *   <li>商品主数据 {@code product}：库存 stock、预警阈值 alertThreshold、售价 price、划线价 originalPrice、
 *       临期日 expiryDate、保质期 shelfLifeDays、生产/采摘日 productionDate、新鲜度 freshnessLevel、
 *       产地 originPlace、上架状态 status。</li>
 *   <li>历史销量 {@code sales_daily}：近 14 天逐日销量 → 计算单品「近 14 天日均销量 avgDaily」，
 *       以及全店 avgDaily 均值 avgAll（用于判定动销偏慢）。</li>
 *   <li>销量预测 {@code SalesForecastService}（复用现有引擎）：门店级未来 H 天日销预测，
 *       用于活动窗口内的「预测需求 forecastDemand = avgDaily × 窗口时长」。
li>
 *   <li>定价规则 {@code PricingRules}（复用现有纯函数）：临期紧迫度 + 库存周转 + 动销热度 → 建议折扣率。</li>
 * </ol>
 *
 * <h3>二、计算规则</h3>
 * <p><b>① 库存阈值触发（决定"做不做、做哪种"）</b></p>
 * <ul>
 *   <li>可售天数 {@code dts = stock / avgDaily}；临期天数 {@code dte = expiryDate - 今天}。</li>
 *   <li>库存紧俏（dts &lt; 7 且不临期）→ <b>跳过</b>，维持原价（避免把好卖的货打折）。</li>
 *   <li>产地直发且新鲜（freshnessLevel=FRESH 且有采摘日、dte&gt;14、有动销）→ 推荐<b>预售</b>（提前锁量）。</li>
 *   <li>临期（dte ≤ 7）或 积压（dts ≥ 45）或 动销偏慢 → 推荐<b>秒杀</b>清仓/试水。</li>
 *   <li>无上述信号 → 跳过（动销正常，暂无需活动）。</li>
 * </ul>
 * <p><b>② 销量预测（决定"建议库存量"）</b></p>
 * <ul>
 *   <li>forecastDemand = round(avgDaily × 窗口时长)；秒杀窗口 2h、预售窗口 3 天。</li>
 *   <li>秒杀建议库存 = min(当前库存, max(10, forecastDemand × 安全系数4))；积压品系数提到 6。</li>
 *   <li>预售建议库存 = round(forecastDemand × 1.5)（按锁量生产，不受现货库存限制）。</li>
 * </ul>
 * <p><b>③ 智能定价（决定"建议价"）</b></p>
 * <ul>
 *   <li>秒杀价 = price × PricingRules 折扣率（临期/积压深折，下限 5 折）。</li>
 *   <li>预售价 = price × max(0.90, PricingRules 折扣率)（锁量优惠，通常浅折）。</li>
 * </ul>
 * <p><b>④ 智能排期（决定"起止时间"）</b></p>
 * <ul>
 *   <li>秒杀：在「今天 10:00 早市 / 今天 18:00 晚市 / 明天 10:00」中择首个 ≥ 现在+30min 的档位，窗口 2 小时。</li>
 *   <li>预售：开订 = 今天/明天 10:00，截单 = 开订 + 3 天，发货 = 截单 + 前置天数（按保质期推算，1~6 天）。</li>
 * </ul>
 *
 * <h3>三、输出结构 {@link ActivityRecommendationVO}</h3>
 * <ul>
 *   <li>{@code config}：引擎参数（窗口/系数/下限/预测模型），便于前端解释。</li>
 *   <li>{@code seckill} / {@code presale}：推荐项，每项含建议标题/价/库存/限购/起止（预售含发货），
 *       以及 {@code inputs}（输入数据快照）+ {@code reasons}（逐条中文依据）+ {@code urgency} + {@code score}。</li>
 *   <li>{@code skipped}：未入选商品及原因（如"库存紧俏，维持原价"）。</li>
 * </ul>
 */
@Service
public class ActivityRecommendationServiceImpl implements ActivityRecommendationService {

    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private SalesDailyMapper salesDailyMapper;
    @Autowired
    private SalesForecastService salesForecastService;

    /** 秒杀窗口（小时） */
    private static final int SECKILL_WINDOW_HOURS = 2;
    /** 预售窗口（天） */
    private static final int PRESALE_WINDOW_DAYS = 3;
    /** 折扣率下限（最多 5 折） */
    private static final BigDecimal MIN_RATE = new BigDecimal("0.50");
    /** 建议库存安全系数（预测需求 × 系数） */
    private static final double STOCK_SAFETY_FACTOR = 4.0;
    /** 积压品安全系数 */
    private static final double OVERSTOCK_SAFETY_FACTOR = 6.0;
    /** 预售锁量系数 */
    private static final double PRESALE_LOCK_FACTOR = 1.5;

    @Override
    public ActivityRecommendationVO recommend(Long userId) {
        Long merchantId = resolveMerchantId(userId);
        LocalDate today = LocalDate.now();
        LocalDateTime now = LocalDateTime.now();

        // ---------- 数据输入①：本店上架商品 ----------
        List<Product> products = productMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query
                .LambdaQueryWrapper<Product>()
                .eq(Product::getMerchantId, merchantId)
                .eq(Product::getStatus, 1));

        // ---------- 数据输入②：近 14 天逐品销量 → avgDaily ----------
        LocalDate from = today.minusDays(14);
        List<SalesDaily> rows = salesDailyMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query
                .LambdaQueryWrapper<SalesDaily>()
                .eq(SalesDaily::getMerchantId, merchantId)
                .ge(SalesDaily::getStatDate, from)
                .lt(SalesDaily::getStatDate, today));
        Map<Long, Integer> soldMap = new HashMap<>();
        for (SalesDaily r : rows) {
            soldMap.merge(r.getProductId(), r.getQuantity() == null ? 0 : r.getQuantity(), Integer::sum);
        }

        double avgAll = products.stream()
                .mapToDouble(p -> soldMap.getOrDefault(p.getId(), 0) / 14.0)
                .filter(v -> v > 0).average().orElse(0);

        // ---------- 数据输入③：门店级销量预测（best-effort，仅取模型名用于解释） ----------
        String forecastModel = null;
        try {
            SalesForecastVO fc = salesForecastService.forecast(userId, 7, 60);
            if (fc != null && fc.getMetrics() != null) {
                forecastModel = fc.getMetrics().getModel();
            }
        } catch (Exception ignored) {
            // 预测失败不影响推荐（以单品 avgDaily 兜底）
        }

        // ---------- 计算每条商品的推荐 ----------
        List<ActivityRecommendationVO.SeckillRec> seckillList = new ArrayList<>();
        List<ActivityRecommendationVO.PresaleRec> presaleList = new ArrayList<>();
        List<ActivityRecommendationVO.SkipItem> skippedList = new ArrayList<>();

        for (Product p : products) {
            int stock = p.getStock() == null ? 0 : p.getStock();
            if (stock <= 0) {
                continue; // 无货不推荐
            }
            double avgDaily = soldMap.getOrDefault(p.getId(), 0) / 14.0;
            long dte = p.getExpiryDate() == null ? 999L : ChronoUnit.DAYS.between(today, p.getExpiryDate());
            double dts = avgDaily > 0 ? stock / avgDaily : 999.0;

            // 定价规则（临期/积压/动销）
            PricingRules.Result pr = PricingRules.compute(dte, dts, avgDaily, avgAll);

            boolean perishable = dte <= 7;
            boolean overstock = dts >= 45;
            boolean slowMoving = avgDaily > 0 && avgAll > 0 && avgDaily < avgAll * 0.5 && dts > 30;
            boolean tight = dts < 7 && dte > 7;
            boolean originDirect = "FRESH".equals(p.getFreshnessLevel()) && p.getProductionDate() != null;

            if (tight) {
                skippedList.add(skip(p, "库存紧俏（可售" + (int) dts + "天），维持原价避免误伤"));
                continue;
            }

            if (originDirect && dte > 14 && avgDaily > 0) {
                presaleList.add(buildPresale(p, today, now, avgDaily, dts, dte, pr));
            } else if (perishable || overstock || slowMoving) {
                seckillList.add(buildSeckill(p, now, avgDaily, dts, dte, overstock, pr));
            } else {
                skippedList.add(skip(p, "动销正常，暂无需活动"));
            }
        }

        // 排序：推荐强度高分在前
        seckillList.sort(Comparator.comparingInt(ActivityRecommendationVO.SeckillRec::getScore).reversed());
        presaleList.sort(Comparator.comparingInt(ActivityRecommendationVO.PresaleRec::getScore).reversed());

        // ---------- 组装输出 ----------
        ActivityRecommendationVO vo = new ActivityRecommendationVO();
        vo.setGeneratedAt(now);
        ActivityRecommendationVO.EngineConfig cfg = new ActivityRecommendationVO.EngineConfig();
        cfg.setSeckillWindowHours(SECKILL_WINDOW_HOURS);
        cfg.setPresaleWindowDays(PRESALE_WINDOW_DAYS);
        cfg.setPresaleDeliveryLeadDays(2); // 默认前置天数，逐项按保质期细化
        cfg.setMinRate(MIN_RATE);
        cfg.setStockSafetyFactor(STOCK_SAFETY_FACTOR);
        cfg.setDataAsOf(today.toString());
        cfg.setForecastModel(forecastModel);
        vo.setConfig(cfg);
        vo.setSeckill(seckillList);
        vo.setPresale(presaleList);
        vo.setSkipped(skippedList);
        return vo;
    }

    // ==================== 秒杀推荐构建 ====================

    private ActivityRecommendationVO.SeckillRec buildSeckill(Product p, LocalDateTime now,
                                                             double avgDaily, double dts, long dte,
                                                             boolean overstock, PricingRules.Result pr) {
        ActivityRecommendationVO.SeckillRec r = new ActivityRecommendationVO.SeckillRec();
        int stock = p.getStock() == null ? 0 : p.getStock();

        // 智能定价
        BigDecimal rate = pr.rate() < 1.0 ? BigDecimal.valueOf(pr.rate()) : new BigDecimal("0.80");
        if (rate.compareTo(MIN_RATE) < 0) {
            rate = MIN_RATE;
        }
        rate = rate.setScale(2, RoundingMode.HALF_UP);
        BigDecimal price = p.getPrice() == null ? BigDecimal.ZERO : p.getPrice();
        BigDecimal seckillPrice = price.multiply(rate).setScale(2, RoundingMode.HALF_UP);

        // 智能排期
        LocalDateTime start = nextSeckillSlot(now);
        LocalDateTime end = start.plusHours(SECKILL_WINDOW_HOURS);

        // 销量预测 → 建议库存
        int forecastDemand = (int) Math.round(avgDaily * SECKILL_WINDOW_HOURS / 24.0);
        double factor = overstock ? OVERSTOCK_SAFETY_FACTOR : STOCK_SAFETY_FACTOR;
        int suggestStock = (int) Math.min(stock, Math.max(10, Math.round(forecastDemand * factor)));
        int limit = suggestStock >= 50 ? 2 : 1;

        r.setProductId(p.getId());
        r.setProductName(p.getName());
        r.setProductImage(p.getMainImage());
        r.setCategoryId(p.getCategoryId());
        r.setFreshnessLevel(p.getFreshnessLevel());
        r.setSuggestTitle(buildTitle(p.getName(), "秒杀"));
        r.setSuggestSeckillPrice(seckillPrice);
        r.setSuggestRate(rate);
        r.setSuggestStock(suggestStock);
        r.setLimitPerUser(limit);
        r.setStartTime(start);
        r.setEndTime(end);

        ActivityRecommendationVO.Inputs inputs = new ActivityRecommendationVO.Inputs();
        inputs.setStock(stock);
        inputs.setAlertThreshold(p.getAlertThreshold());
        inputs.setAvgDaily(round2(avgDaily));
        inputs.setDaysToStockout(round2(dts));
        inputs.setDaysToExpiry(dte);
        inputs.setForecastDemand(Math.max(0, forecastDemand));
        inputs.setPrice(price);
        r.setInputs(inputs);

        List<String> reasons = new ArrayList<>();
        if (pr.reason() != null && !pr.reason().isEmpty()) {
            for (String part : pr.reason().split(" \\+ ")) {
                if (!part.isEmpty()) {
                    reasons.add(part);
                }
            }
        }
        reasons.add("库存可售" + (int) dts + "天" + (overstock ? "（积压）" : ""));
        reasons.add("近14天日均销" + round2(avgDaily) + "件，建议秒杀库存" + suggestStock + "件");
        reasons.add("智能排期：" + md(start) + " " + hhmm(start) + " 开抢（" + SECKILL_WINDOW_HOURS + "小时场）");
        r.setReasons(reasons);

        String urgency = overstock ? "HIGH" : PricingRules.urgencyOf(rate.doubleValue());
        r.setUrgency(urgency);
        int score = urgencyScore(urgency) + Math.min(10, (int) Math.round(avgDaily));
        r.setScore(score);
        return r;
    }

    // ==================== 预售推荐构建 ====================

    private ActivityRecommendationVO.PresaleRec buildPresale(Product p, LocalDate today, LocalDateTime now,
                                                             double avgDaily, double dts, long dte,
                                                             PricingRules.Result pr) {
        ActivityRecommendationVO.PresaleRec r = new ActivityRecommendationVO.PresaleRec();
        int stock = p.getStock() == null ? 0 : p.getStock();

        // 智能定价：预售是锁量优惠，浅折；若本身临期/动销慢则用定价规则折扣
        BigDecimal baseRate = pr.rate() < 1.0 ? BigDecimal.valueOf(pr.rate()) : new BigDecimal("0.90");
        if (baseRate.compareTo(MIN_RATE) < 0) {
            baseRate = MIN_RATE;
        }
        baseRate = baseRate.setScale(2, RoundingMode.HALF_UP);
        BigDecimal price = p.getPrice() == null ? BigDecimal.ZERO : p.getPrice();
        BigDecimal presalePrice = price.multiply(baseRate).setScale(2, RoundingMode.HALF_UP);

        // 智能排期
        LocalDateTime start = nextPresaleSlot(now);
        LocalDateTime end = start.plusDays(PRESALE_WINDOW_DAYS);
        int lead = deliveryLeadDays(p);
        LocalDateTime delivery = end.plusDays(lead);

        // 销量预测 → 建议库存（按锁量生产，不受现货限制）
        int forecastDemand = (int) Math.round(avgDaily * PRESALE_WINDOW_DAYS);
        int suggestStock = (int) Math.round(forecastDemand * PRESALE_LOCK_FACTOR);
        int limit = suggestStock >= 30 ? 3 : 2;

        r.setProductId(p.getId());
        r.setProductName(p.getName());
        r.setProductImage(p.getMainImage());
        r.setCategoryId(p.getCategoryId());
        r.setFreshnessLevel(p.getFreshnessLevel());
        r.setSuggestTitle(buildTitle(p.getName(), "预售"));
        r.setSuggestPresalePrice(presalePrice);
        r.setSuggestRate(baseRate);
        r.setSuggestStock(suggestStock);
        r.setLimitPerUser(limit);
        r.setStartTime(start);
        r.setEndTime(end);
        r.setDeliveryTime(delivery);

        ActivityRecommendationVO.Inputs inputs = new ActivityRecommendationVO.Inputs();
        inputs.setStock(stock);
        inputs.setAlertThreshold(p.getAlertThreshold());
        inputs.setAvgDaily(round2(avgDaily));
        inputs.setDaysToStockout(round2(dts));
        inputs.setDaysToExpiry(dte);
        inputs.setForecastDemand(Math.max(0, forecastDemand));
        inputs.setPrice(price);
        r.setInputs(inputs);

        List<String> reasons = new ArrayList<>();
        reasons.add("产地直发可预订，提前锁量（采摘日" + p.getProductionDate() + "）");
        if (pr.reason() != null && !pr.reason().isEmpty()) {
            reasons.add("兼顾：" + pr.reason());
        }
        reasons.add("近14天日均销" + round2(avgDaily) + "件，预售窗口(" + PRESALE_WINDOW_DAYS + "天)预测需求" + forecastDemand + "件");
        reasons.add("预售价=原价×" + baseRate + "（锁量优惠）");
        reasons.add("排期：" + md(start) + " 开订 → " + md(end) + " 截单 → 预计" + md(delivery) + "发货");
        r.setReasons(reasons);

        r.setUrgency("MEDIUM");
        int score = 65 + Math.min(15, (int) Math.round(avgDaily));
        r.setScore(score);
        return r;
    }

    // ==================== 排期档位 ====================

    /** 秒杀档位：今天10:00早市 / 今天18:00晚市 / 明天10:00，取首个 ≥ now+30min */
    private LocalDateTime nextSeckillSlot(LocalDateTime now) {
        LocalDate d = now.toLocalDate();
        LocalDateTime[] cands = {
                d.atTime(10, 0),
                d.atTime(18, 0),
                d.plusDays(1).atTime(10, 0)
        };
        for (LocalDateTime c : cands) {
            if (!c.isBefore(now.plusMinutes(30))) {
                return c;
            }
        }
        return d.plusDays(1).atTime(10, 0);
    }

    /** 预售开订：今天10:00（已过则明天10:00） */
    private LocalDateTime nextPresaleSlot(LocalDateTime now) {
        LocalDate d = now.toLocalDate();
        LocalDateTime today10 = d.atTime(10, 0);
        return !today10.isBefore(now.plusMinutes(30)) ? today10 : d.plusDays(1).atTime(10, 0);
    }

    /** 预售发货前置天数：按保质期推算，1~6 天 */
    private int deliveryLeadDays(Product p) {
        if (p.getShelfLifeDays() != null && p.getShelfLifeDays() > 0) {
            int lead = (int) Math.round(p.getShelfLifeDays() * 0.3);
            return Math.max(1, Math.min(6, lead));
        }
        return 2;
    }

    // ==================== 工具 ====================

    private ActivityRecommendationVO.SkipItem skip(Product p, String reason) {
        ActivityRecommendationVO.SkipItem s = new ActivityRecommendationVO.SkipItem();
        s.setProductId(p.getId());
        s.setProductName(p.getName());
        s.setReason(reason);
        return s;
    }

    private String buildTitle(String name, String kind) {
        return name + " · 智能" + kind + "推荐";
    }

    private int urgencyScore(String u) {
        return switch (u) {
            case "HIGH" -> 90;
            case "MEDIUM" -> 70;
            default -> 55;
        };
    }

    private double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private String md(LocalDateTime t) {
        return (t.getMonthValue()) + "月" + t.getDayOfMonth() + "日";
    }

    private String hhmm(LocalDateTime t) {
        return String.format("%02d:%02d", t.getHour(), t.getMinute());
    }

    private Long resolveMerchantId(Long userId) {
        Merchant m = merchantMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Merchant>()
                        .eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用商家中心");
        }
        return m.getId();
    }
}
