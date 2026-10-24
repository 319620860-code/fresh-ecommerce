package com.fresh.dto;

import java.math.BigDecimal;

/**
 * 下单行：商品 + 数量 + 成交单价（购物车/直购用当前价，秒杀用秒杀价）。
 */
public record OrderLine(Long productId, Integer quantity, BigDecimal price) {
}
