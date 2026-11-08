package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.algorithm.PriceGuardRules;
import com.fresh.common.BizException;
import com.fresh.dto.PriceLogVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.entity.ProductPriceLog;
import com.fresh.entity.User;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.ProductPriceLogMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.ProductPriceAuditService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 价格变更审计实现（P0-3）：护栏判定走 {@link PriceGuardRules} 纯函数，本类只负责取数、落库与商家隔离。
 */
@Service
public class ProductPriceAuditServiceImpl implements ProductPriceAuditService {

    @Autowired
    private ProductPriceLogMapper priceLogMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private UserMapper userMapper;

    /** 毛利下限（0.15 = 15%）：新售价低于 成本×(1+该值) 时告警；低于成本价直接拒绝 */
    @Value("${pricing.margin-floor:0.15}")
    private BigDecimal marginFloor;

    @Override
    public PriceGuard guard(Product product, BigDecimal newPrice) {
        PriceGuardRules.Verdict verdict = PriceGuardRules.evaluate(
                product == null ? null : product.getCostPrice(), newPrice, marginFloor);
        if (verdict == null) {
            return null;
        }
        if (PriceGuardRules.PRICE_BELOW_COST.equals(verdict.code())) {
            // 硬拒绝：调用方事务内尚未写 product.price，也不得写审计
            throw new BizException(verdict.message());
        }
        return new PriceGuard(verdict.code(), verdict.message());
    }

    @Override
    public ProductPriceLog record(Product product, BigDecimal oldPrice, BigDecimal newPrice,
                                  BigDecimal oldOriginalPrice, BigDecimal newOriginalPrice,
                                  String source, Long refId, Long operatorId) {
        if (product == null) {
            return null;
        }
        // 同一价格重复保存不产生日志（售价、划线价都未变化）
        if (same(oldPrice, newPrice) && same(oldOriginalPrice, newOriginalPrice)) {
            return null;
        }
        ProductPriceLog log = new ProductPriceLog();
        log.setProductId(product.getId());
        log.setMerchantId(product.getMerchantId());
        log.setOldPrice(oldPrice);
        log.setNewPrice(newPrice);
        log.setOldOriginalPrice(oldOriginalPrice);
        log.setNewOriginalPrice(newOriginalPrice);
        log.setSource(StringUtils.hasText(source) ? source : "MANUAL");
        log.setRefId(refId);
        log.setOperatorId(operatorId);
        log.setCreatedAt(LocalDateTime.now());
        priceLogMapper.insert(log);
        return log;
    }

    @Override
    public List<PriceLogVO> list(Long userId, Long productId, int limit) {
        Long merchantId = resolveMerchantId(userId);
        Product p = productMapper.selectById(productId);
        if (p == null || !merchantId.equals(p.getMerchantId())) {
            throw new BizException("商品不存在或无权查看改价历史");
        }
        return toVOs(selectLogs(productId, limit), p, false);
    }

    @Override
    public List<PriceLogVO> listForAdmin(Long productId, int limit) {
        Product p = productMapper.selectById(productId);
        if (p == null) {
            throw new BizException("商品不存在：" + productId);
        }
        return toVOs(selectLogs(productId, limit), p, true);
    }

    /** 按商品读取最近 limit 条日志（limit 钳制 1~200） */
    private List<ProductPriceLog> selectLogs(Long productId, int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        return priceLogMapper.selectList(new LambdaQueryWrapper<ProductPriceLog>()
                .eq(ProductPriceLog::getProductId, productId)
                .orderByDesc(ProductPriceLog::getCreatedAt)
                .orderByDesc(ProductPriceLog::getId)
                .last("limit " + size));
    }

    @Override
    public Map<String, Object> warnings() {
        // 一次取最近 5000 条改价日志，按商品分组后各留最近 20 条（与 Mock 的「每商品最近 20 条」同口径）
        List<ProductPriceLog> logs = priceLogMapper.selectList(new LambdaQueryWrapper<ProductPriceLog>()
                .orderByDesc(ProductPriceLog::getCreatedAt)
                .orderByDesc(ProductPriceLog::getId)
                .last("limit 5000"));
        Map<Long, List<ProductPriceLog>> byProduct = new java.util.LinkedHashMap<>();
        for (ProductPriceLog log : logs) {
            if (log.getProductId() == null) {
                continue;
            }
            List<ProductPriceLog> list = byProduct.computeIfAbsent(log.getProductId(), k -> new java.util.ArrayList<>());
            if (list.size() < 20) {
                list.add(log);
            }
        }
        if (byProduct.isEmpty()) {
            return emptyWarnings();
        }
        Map<Long, Product> products = productMapper.selectBatchIds(byProduct.keySet()).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        int total = 0;
        for (Map.Entry<Long, List<ProductPriceLog>> entry : byProduct.entrySet()) {
            Product product = products.get(entry.getKey());
            if (product == null) {
                continue;
            }
            for (ProductPriceLog log : entry.getValue()) {
                PriceGuardRules.Verdict verdict = PriceGuardRules.evaluate(
                        product.getCostPrice(), log.getNewPrice(), marginFloor);
                if (verdict != null) {
                    counts.merge(verdict.code(), 1, Integer::sum);
                    total++;
                }
            }
        }
        List<Map<String, Object>> byCode = counts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .map(e -> {
                    Map<String, Object> row = new java.util.LinkedHashMap<>();
                    row.put("code", e.getKey());
                    row.put("count", e.getValue());
                    return row;
                })
                .toList();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("total", total);
        out.put("byCode", byCode);
        return out;
    }

    private Map<String, Object> emptyWarnings() {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("total", 0);
        out.put("byCode", java.util.List.of());
        return out;
    }

    /**
     * 日志 → VO。annotateWarning=true 时用商品当前成本价回算毛利告警码（仅管理端使用）；
     * 商家端保持原有响应口径，不返回 warningCode / warningMessage。
     */
    private List<PriceLogVO> toVOs(List<ProductPriceLog> logs, Product product, boolean annotateWarning) {
        List<Long> operatorIds = logs.stream()
                .map(ProductPriceLog::getOperatorId).filter(java.util.Objects::nonNull)
                .distinct().toList();
        Map<Long, User> users = operatorIds.isEmpty() ? Map.of()
                : userMapper.selectBatchIds(operatorIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        return logs.stream().map(l -> {
            PriceLogVO vo = new PriceLogVO();
            vo.setId(l.getId());
            vo.setProductId(l.getProductId());
            vo.setOldPrice(l.getOldPrice());
            vo.setNewPrice(l.getNewPrice());
            vo.setOldOriginalPrice(l.getOldOriginalPrice());
            vo.setNewOriginalPrice(l.getNewOriginalPrice());
            vo.setSource(l.getSource());
            vo.setSourceLabel(sourceLabel(l.getSource()));
            vo.setRefId(l.getRefId());
            vo.setOperatorId(l.getOperatorId());
            User u = l.getOperatorId() == null ? null : users.get(l.getOperatorId());
            if (u != null) {
                vo.setOperatorName(StringUtils.hasText(u.getNickname()) ? u.getNickname() : u.getUsername());
            }
            if (annotateWarning) {
                PriceGuardRules.Verdict verdict = PriceGuardRules.evaluate(
                        product.getCostPrice(), l.getNewPrice(), marginFloor);
                if (verdict != null) {
                    vo.setWarningCode(verdict.code());
                    vo.setWarningMessage(verdict.message());
                }
            }
            vo.setCreatedAt(l.getCreatedAt());
            return vo;
        }).toList();
    }

    private String sourceLabel(String source) {
        if (source == null) {
            return "未知来源";
        }
        return switch (source) {
            case "MANUAL" -> "手动改价";
            case "DYNAMIC_PRICING" -> "智能定价";
            case "SECKILL" -> "秒杀活动";
            case "BATCH_IMPORT" -> "批量导入";
            default -> source;
        };
    }

    /** null 归一：null 与 null 视为相同，避免历史 null 划线价被当成变更 */
    private boolean same(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return a == null && b == null;
        }
        return a.compareTo(b) == 0;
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
