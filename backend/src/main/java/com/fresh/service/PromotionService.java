package com.fresh.service;

import com.fresh.dto.PromotionLine;
import com.fresh.dto.PromotionResult;

import java.util.List;

/**
 * 优惠计算引擎：会员价 + 优惠券 + 积分抵扣 三者叠加，是下单与结算预览的单一真相来源。
 */
public interface PromotionService {

    /**
     * 计算订单优惠。
     *
     * @param userId       用户（决定会员折扣率 / 积分余额）
     * @param lines        商品行（productId + quantity，价格由引擎权威计算）
     * @param userCouponId 选中的用户券（null=不使用）
     * @param usePoints    是否使用积分抵扣
     * @return 各项优惠 + 可用券列表
     */
    PromotionResult calculate(Long userId, List<PromotionLine> lines, Long userCouponId, boolean usePoints);

    /** 多券叠加：同类（满减/折扣）取最优一张，满减与折扣可叠加，总额封顶商品总额 */
    PromotionResult calculate(Long userId, List<PromotionLine> lines, List<Long> couponIds, boolean usePoints);
}
