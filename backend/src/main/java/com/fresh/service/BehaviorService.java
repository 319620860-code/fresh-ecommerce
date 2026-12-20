package com.fresh.service;

import java.util.List;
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
     * 批量记录同一类型/来源的多条行为（典型场景：一屏商品卡片的曝光）。
     *
     * <p>为什么需要它：曝光是按商品逐条产生的，一个推荐位 8 个商品就是 8 次请求。
     * 在跨境链路上每个请求都要付一次往返，8 次曝光请求会与首页首屏的真实数据请求抢带宽。
     * 合并成一次请求后，HTTP 往返从 N 次降到 1 次，落库语义不变（仍逐条 record，保留 5 分钟去重）。</p>
     *
     * <p>默认实现逐条委托 {@link #record}，不改变任何既有实现的行为。</p>
     */
    default void recordBatch(Long userId, List<Long> productIds, String type, String source) {
        if (productIds == null) {
            return;
        }
        for (Long productId : productIds) {
            if (productId != null) {
                record(userId, productId, type, source);
            }
        }
    }

    /**
     * 近 N 天商品行为权重：VIEW/CLICK=1、CART=3、ORDER=5，按次数累加。
     */
    Map<Long, Double> getProductWeights(Long userId, int days);

    /**
     * 近 N 天点击/加购/下单商品所属分类集合（用于偏好分类加权）。
     */
    Set<Long> getRecentCategoryIds(Long userId, int days);
}
