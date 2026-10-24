package com.fresh.service;

import com.fresh.dto.ActivityRecommendationVO;

/**
 * 智能活动推荐引擎：基于库存、销量、临期、销量预测等数据，
 * 自动计算秒杀 / 预售的「参与商品范围、建议定价、建议库存、起止排期」，
 * 供商家一键采纳或微调后采纳。
 */
public interface ActivityRecommendationService {

    /**
     * 生成本店的活动推荐清单。
     *
     * @param userId 商家登录用户 id（用于解析店铺）
     * @return 推荐结果（秒杀 / 预售 / 跳过），含计算依据与引擎参数
     */
    ActivityRecommendationVO recommend(Long userId);
}
