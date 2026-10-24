package com.fresh.service;

import com.fresh.dto.PricingSuggestionVO;

import java.math.BigDecimal;
import java.util.List;

/**
 * 智能定价：动态折扣建议与采纳。
 */
public interface DynamicPricingService {

    /** 本店在售商品的定价建议（按紧急度排序） */
    List<PricingSuggestionVO> suggestions(Long userId);

    /** 采纳建议：为商品创建/更新动态折扣（写入 discount_reminder） */
    void apply(Long userId, Long productId, BigDecimal rate);

    /** 撤销动态折扣（失效该商品当前折扣） */
    void revert(Long userId, Long productId);
}
