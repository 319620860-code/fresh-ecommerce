package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 优惠计算入参：商品行（不含价格，价格由引擎基于会员等级/折后价权威计算）。
 */
@Data
public class PromotionLine {
    private Long productId;
    /** 规格 product_spec.id（可选）；指定后按规格级价格计算会员价 */
    private Long specId;
    private Integer quantity;
    /** 指定成交价（秒杀/预售等场景）；null 表示由引擎按售价/折后价 × 会员折扣计算 */
    private BigDecimal price;
}
