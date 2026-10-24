package com.fresh.service;

import java.util.Map;
import java.util.Set;

/**
 * 用户行为埋点服务：记录行为 + 聚合用户偏好（供个性化推荐使用）。
 */
public interface BehaviorService {

    /**
     * 记录一条行为（同用户同商品同类型 5 分钟内去重，防重复点击/脚本刷）。
     */
    void record(Long userId, Long productId, String type, String source);

    /**
     * 近 N 天商品行为权重：VIEW/CLICK=1、CART=3、ORDER=5，按次数累加。
     */
    Map<Long, Double> getProductWeights(Long userId, int days);

    /**
     * 近 N 天点击/加购/下单商品所属分类集合（用于偏好分类加权）。
     */
    Set<Long> getRecentCategoryIds(Long userId, int days);
}
