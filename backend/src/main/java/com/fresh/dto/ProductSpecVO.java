package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 商品规格 VO（C 端详情 / 商家规格管理共用）。
 */
@Data
public class ProductSpecVO {

    private Long id;

    private Long productId;

    private String specName;

    private String specAttrs;

    private Integer specWeight;

    private BigDecimal price;

    private BigDecimal originalPrice;

    private Integer status;

    private Integer sort;

    /**
     * 是否可选可下单：规格启用（status=1）且商品本身可购买（在售 + 店铺已过审）。
     * C 端详情/确认页据此把失效规格标灰并禁止购买，避免静默回落商品基础价。
     */
    private Boolean available;
}
