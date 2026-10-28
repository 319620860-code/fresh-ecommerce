package com.fresh.dto;

import lombok.Data;

import java.util.List;

/**
 * 购物车搭配购视图（P1-5）：按全站已支付订单的商品共现推荐「常一起买」。
 */
@Data
public class CartCrossSellVO {

    private List<CartCrossSellItemVO> items;

    /** 推荐依据：购物车内的商品 */
    private List<BasedOn> basedOn;

    private Boolean cartEmpty;

    /** 展示文案：买「A、B」的人还买了 / 大家都在买 */
    private String summary;

    @Data
    public static class BasedOn {
        private Long productId;
        private String name;
    }
}
