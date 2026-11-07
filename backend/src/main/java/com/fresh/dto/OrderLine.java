package com.fresh.dto;

import java.math.BigDecimal;

/**
 * 下单行：商品 + 数量 + 成交单价（购物车/直购用当前价，秒杀用秒杀价）。
 */
public record OrderLine(Long productId, Long specId, Integer quantity, BigDecimal price) {

    /** 兼容未选规格的下单行（购物车 / 秒杀 / 预售），specId 为空走商品默认价。 */
    public OrderLine(Long productId, Integer quantity, BigDecimal price) {
        this(productId, null, quantity, price);
    }
}
