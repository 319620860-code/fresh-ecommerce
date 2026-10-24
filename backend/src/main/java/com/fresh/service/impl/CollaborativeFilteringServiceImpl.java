package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.entity.UserBehavior;
import com.fresh.mapper.UserBehaviorMapper;
import com.fresh.service.CollaborativeFilteringService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 协同过滤服务实现（物品共现 / user-based 简化版）。
 *
 * <p>思路（数据量小，实时内存计算）：</p>
 * <ol>
 *   <li>取我近 90 天有点击/加购/下单的商品集合 A；</li>
 *   <li>找出也对这些商品有过行为的「邻居用户」；</li>
 *   <li>统计邻居用户对「我不曾交互」商品的行为次数，作为共现强度候选。</li>
 * </ol>
 */
@Service
public class CollaborativeFilteringServiceImpl implements CollaborativeFilteringService {

    @Autowired
    private UserBehaviorMapper behaviorMapper;

    private static final int DAYS = 90;

    @Override
    public Map<Long, Integer> recommendScores(Long userId, int limit) {
        if (userId == null || limit <= 0) {
            return Map.of();
        }
        LocalDateTime since = LocalDateTime.now().minusDays(DAYS);

        // 1) 我的交互商品
        List<UserBehavior> mine = behaviorMapper.selectList(new LambdaQueryWrapper<UserBehavior>()
                .eq(UserBehavior::getUserId, userId)
                .in(UserBehavior::getBehaviorType, "CLICK", "CART", "ORDER")
                .gt(UserBehavior::getCreatedAt, since)
                .last("limit 300"));
        Set<Long> myProducts = mine.stream().map(UserBehavior::getProductId).collect(Collectors.toSet());
        if (myProducts.isEmpty()) {
            return Map.of();
        }

        // 2) 与我有共同商品行为的邻居用户
        List<UserBehavior> others = behaviorMapper.selectList(new LambdaQueryWrapper<UserBehavior>()
                .ne(UserBehavior::getUserId, userId)
                .in(UserBehavior::getProductId, myProducts)
                .in(UserBehavior::getBehaviorType, "CLICK", "CART", "ORDER")
                .gt(UserBehavior::getCreatedAt, since)
                .last("limit 2000"));
        Set<Long> neighbors = others.stream().map(UserBehavior::getUserId).collect(Collectors.toSet());
        if (neighbors.isEmpty()) {
            return Map.of();
        }

        // 3) 邻居用户对「我不曾交互」商品的行为，按商品累计共现强度
        List<UserBehavior> neighborBehaviors = behaviorMapper.selectList(new LambdaQueryWrapper<UserBehavior>()
                .in(UserBehavior::getUserId, neighbors)
                .notIn(UserBehavior::getProductId, myProducts)
                .in(UserBehavior::getBehaviorType, "CLICK", "CART", "ORDER")
                .gt(UserBehavior::getCreatedAt, since)
                .last("limit 3000"));
        Map<Long, Integer> scores = new HashMap<>();
        for (UserBehavior b : neighborBehaviors) {
            scores.merge(b.getProductId(), 1, Integer::sum);
        }
        return scores.entrySet().stream()
                .sorted(Map.Entry.<Long, Integer>comparingByValue().reversed())
                .limit(limit)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, LinkedHashMap::new));
    }
}
