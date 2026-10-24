package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.entity.Product;
import com.fresh.entity.UserBehavior;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.UserBehaviorMapper;
import com.fresh.service.BehaviorService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 用户行为埋点服务实现。
 */
@Service
public class BehaviorServiceImpl implements BehaviorService {

    @Autowired
    private UserBehaviorMapper behaviorMapper;
    @Autowired
    private ProductMapper productMapper;

    /** 允许的行为类型 */
    private static final Set<String> TYPES = Set.of("VIEW", "CLICK", "CART", "ORDER", "EXPOSE");
    /** 去重窗口（分钟）：同用户同商品同类型窗口内只记一次 */
    private static final int DEDUP_MINUTES = 5;

    @Override
    @Transactional
    public void record(Long userId, Long productId, String type, String source) {
        if (userId == null || productId == null || type == null || !TYPES.contains(type)) {
            return;
        }
        Long cnt = behaviorMapper.selectCount(new LambdaQueryWrapper<UserBehavior>()
                .eq(UserBehavior::getUserId, userId)
                .eq(UserBehavior::getProductId, productId)
                .eq(UserBehavior::getBehaviorType, type)
                .gt(UserBehavior::getCreatedAt, LocalDateTime.now().minusMinutes(DEDUP_MINUTES)));
        if (cnt != null && cnt > 0) {
            return;
        }
        UserBehavior b = new UserBehavior();
        b.setUserId(userId);
        b.setProductId(productId);
        b.setBehaviorType(type);
        b.setSource(source);
        behaviorMapper.insert(b);
    }

    @Override
    public Map<Long, Double> getProductWeights(Long userId, int days) {
        if (userId == null || days <= 0) {
            return Map.of();
        }
        List<UserBehavior> list = behaviorMapper.selectList(new LambdaQueryWrapper<UserBehavior>()
                .eq(UserBehavior::getUserId, userId)
                .in(UserBehavior::getBehaviorType, "VIEW", "CLICK", "CART", "ORDER")
                .gt(UserBehavior::getCreatedAt, LocalDateTime.now().minusDays(days))
                .orderByDesc(UserBehavior::getCreatedAt)
                .last("limit 300"));
        Map<Long, Double> weights = new HashMap<>();
        for (UserBehavior b : list) {
            double v = switch (b.getBehaviorType()) {
                case "VIEW", "CLICK" -> 1.0;
                case "CART" -> 3.0;
                case "ORDER" -> 5.0;
                default -> 0.0;
            };
            if (v > 0) {
                weights.merge(b.getProductId(), v, Double::sum);
            }
        }
        return weights;
    }

    @Override
    public Set<Long> getRecentCategoryIds(Long userId, int days) {
        if (userId == null || days <= 0) {
            return Set.of();
        }
        List<UserBehavior> list = behaviorMapper.selectList(new LambdaQueryWrapper<UserBehavior>()
                .eq(UserBehavior::getUserId, userId)
                .in(UserBehavior::getBehaviorType, "CLICK", "CART", "ORDER")
                .gt(UserBehavior::getCreatedAt, LocalDateTime.now().minusDays(days))
                .orderByDesc(UserBehavior::getCreatedAt)
                .last("limit 200"));
        List<Long> productIds = list.stream().map(UserBehavior::getProductId).distinct().toList();
        if (productIds.isEmpty()) {
            return Set.of();
        }
        return productMapper.selectBatchIds(productIds).stream()
                .map(Product::getCategoryId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
