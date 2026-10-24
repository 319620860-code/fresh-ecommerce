package com.fresh.service;

import java.util.Map;

/**
 * 协同过滤推荐：基于用户共同行为（item co-occurrence）找出「相似用户也感兴趣」的商品。
 */
public interface CollaborativeFilteringService {

    /**
     * 计算候选商品协同过滤得分。
     *
     * @param userId 用户（为空返回空）
     * @param limit  返回候选数量上限
     * @return productId → 共现强度（越大越相似），按强度降序
     */
    Map<Long, Integer> recommendScores(Long userId, int limit);
}
