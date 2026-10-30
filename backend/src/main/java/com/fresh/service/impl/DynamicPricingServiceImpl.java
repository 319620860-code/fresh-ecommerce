package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.algorithm.PricingRules;
import com.fresh.common.BizException;
import com.fresh.dto.PricingSuggestionVO;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.entity.SalesDaily;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.service.DynamicPricingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 智能定价实现：规则引擎（临期紧迫度 + 库存周转 + 动销热度）计算建议折扣率，
 * 一键采纳后写入/更新 discount_reminder，前台商品页即时显示折后价。
 */
@Service
public class DynamicPricingServiceImpl implements DynamicPricingService {

    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private SalesDailyMapper salesDailyMapper;
    @Autowired
    private DiscountReminderMapper discountReminderMapper;

    /** 折扣率下限（最多 5 折） */
    private static final BigDecimal MIN_RATE = new BigDecimal("0.50");

    @Override
    public List<PricingSuggestionVO> suggestions(Long userId) {
        Long merchantId = resolveMerchantId(userId);
        LocalDate today = LocalDate.now();

        List<Product> products = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getMerchantId, merchantId)
                .eq(Product::getStatus, 1));
        if (products.isEmpty()) {
            return List.of();
        }

        // 近 14 天各商品日均销量
        LocalDate from = today.minusDays(14);
        List<SalesDaily> rows = salesDailyMapper.selectList(new LambdaQueryWrapper<SalesDaily>()
                .eq(SalesDaily::getMerchantId, merchantId)
                .ge(SalesDaily::getStatDate, from)
                .lt(SalesDaily::getStatDate, today));
        Map<Long, Integer> soldMap = new HashMap<>();
        for (SalesDaily r : rows) {
            soldMap.merge(r.getProductId(), r.getQuantity() == null ? 0 : r.getQuantity(), Integer::sum);
        }

        // 当前生效折扣
        List<Long> ids = products.stream().map(Product::getId).toList();
        Map<Long, DiscountReminder> curMap = new HashMap<>();
        for (DiscountReminder d : discountReminderMapper.selectList(new LambdaQueryWrapper<DiscountReminder>()
                .in(DiscountReminder::getProductId, ids)
                .eq(DiscountReminder::getStatus, 1)
                .lt(DiscountReminder::getStartTime, LocalDateTime.now())
                .gt(DiscountReminder::getEndTime, LocalDateTime.now()))) {
            curMap.putIfAbsent(d.getProductId(), d);
        }

        // 全店平均日均（用于判定「动销偏慢」）
        double avgAll = products.stream()
                .mapToDouble(p -> soldMap.getOrDefault(p.getId(), 0) / 14.0)
                .filter(v -> v > 0).average().orElse(0);

        List<PricingSuggestionVO> list = new ArrayList<>();
        for (Product p : products) {
            list.add(build(p, today, soldMap.getOrDefault(p.getId(), 0) / 14.0, avgAll, curMap.get(p.getId())));
        }
        list.sort(Comparator
                .comparingInt((PricingSuggestionVO v) -> urgencyRank(v.getUrgency()))
                .thenComparingDouble(PricingSuggestionVO::getDaysToStockout));
        return list;
    }

    private PricingSuggestionVO build(Product p, LocalDate today, double avgDaily, double avgAll,
                                      DiscountReminder cur) {
        PricingSuggestionVO vo = new PricingSuggestionVO();
        vo.setProductId(p.getId());
        vo.setProductName(p.getName());
        vo.setProductImage(p.getMainImage());
        vo.setPrice(p.getPrice());
        vo.setOriginalPrice(p.getOriginalPrice());
        vo.setStock(p.getStock() == null ? 0 : p.getStock());
        vo.setExpiryDate(p.getExpiryDate());

        long dte = p.getExpiryDate() == null ? 999 : ChronoUnit.DAYS.between(today, p.getExpiryDate());
        double dts = avgDaily > 0 ? vo.getStock() / avgDaily : 999;
        vo.setDaysToExpiry(dte);
        vo.setAvgDaily(round2(avgDaily));
        vo.setDaysToStockout(round2(dts));

        // ---------- 规则引擎（纯函数实现见 com.fresh.algorithm.PricingRules，便于单元测试） ----------
        PricingRules.Result rule = PricingRules.compute(dte, dts, avgDaily, avgAll);
        double rate = rule.rate();
        BigDecimal rateBd = PricingRules.scaleRate(rate);
        vo.setSuggestRate(rateBd);
        vo.setSuggestPrice(p.getPrice().multiply(rateBd).setScale(2, RoundingMode.HALF_UP));
        vo.setReason(rule.reason());
        vo.setUrgency(PricingRules.urgencyOf(rate));

        if (cur != null) {
            vo.setCurrentRate(cur.getDiscountRate());
            vo.setCurrentDiscountPrice(cur.getDiscountPrice());
        }
        return vo;
    }

    @Override
    @Transactional
    public void apply(Long userId, Long productId, BigDecimal rate) {
        Long merchantId = resolveMerchantId(userId);
        Product p = productMapper.selectById(productId);
        if (p == null || !merchantId.equals(p.getMerchantId())) {
            throw new BizException("商品不存在或无权操作");
        }
        BigDecimal r = (rate == null ? BigDecimal.ONE : rate).setScale(2, RoundingMode.HALF_UP);
        if (r.compareTo(BigDecimal.ONE) > 0) {
            r = BigDecimal.ONE;
        }
        if (r.compareTo(MIN_RATE) < 0) {
            r = MIN_RATE;
        }

        // 失效该商品当前生效折扣
        discountReminderMapper.update(null, new LambdaUpdateWrapper<DiscountReminder>()
                .eq(DiscountReminder::getProductId, productId)
                .eq(DiscountReminder::getStatus, 1)
                .set(DiscountReminder::getStatus, 0));

        DiscountReminder d = new DiscountReminder();
        d.setProductId(productId);
        d.setOriginalPrice(p.getPrice());
        d.setDiscountRate(r);
        d.setDiscountPrice(p.getPrice().multiply(r).setScale(2, RoundingMode.HALF_UP));
        d.setReason("DYNAMIC");
        // 立即生效：回退 2 秒，避免「采纳后同秒下单」因 SQL 严格小于被判定为未生效
        d.setStartTime(LocalDateTime.now().minusSeconds(2));
        LocalDateTime end = LocalDateTime.now().plusDays(7);
        if (p.getExpiryDate() != null) {
            LocalDateTime exp = p.getExpiryDate().atTime(23, 59, 59);
            if (exp.isBefore(end)) {
                end = exp;
            }
        }
        d.setEndTime(end);
        d.setStatus(1);
        discountReminderMapper.insert(d);
    }

    @Override
    @Transactional
    public void revert(Long userId, Long productId) {
        Long merchantId = resolveMerchantId(userId);
        Product p = productMapper.selectById(productId);
        if (p == null || !merchantId.equals(p.getMerchantId())) {
            throw new BizException("商品不存在或无权操作");
        }
        discountReminderMapper.update(null, new LambdaUpdateWrapper<DiscountReminder>()
                .eq(DiscountReminder::getProductId, productId)
                .eq(DiscountReminder::getStatus, 1)
                .set(DiscountReminder::getStatus, 0));
    }

    private int urgencyRank(String u) {
        switch (u) {
            case "HIGH": return 0;
            case "MEDIUM": return 1;
            case "LOW": return 2;
            default: return 3;
        }
    }

    private double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private Long resolveMerchantId(Long userId) {
        Merchant m = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用商家中心");
        }
        return m.getId();
    }
}
