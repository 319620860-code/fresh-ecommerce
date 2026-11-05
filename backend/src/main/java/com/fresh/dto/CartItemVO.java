package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 购物车条目 VO（含商品快照信息与小计）。
 */
@Data
public class CartItemVO {

    private Long id;

    private Long productId;

    private String name;

    private String subtitle;

    private String mainImage;

    /** 售价（折后价） */
    private BigDecimal price;

    /** 原价 */
    private BigDecimal originalPrice;

    /** 临期折扣价 */
    private BigDecimal discountPrice;

    private String unit;

    private Integer stock;

    private String freshnessLevel;

    private Integer coldChainRequired;

    /** 购买数量 */
    private Integer quantity;

    /** 商品所属店铺 id（跨店合单时前端按店铺分组展示） */
    private Long merchantId;

    /** 店铺名称（查不到时为 null） */
    private String merchantName;

    /** 是否选中结算：1-选中 0-未选中 */
    private Integer checked;

    /** 小计 = price * quantity */
    private BigDecimal subtotal;

    /** 是否失效（商品已下架 / 售罄 / 库存不足），前端单独分区展示 */
    private Boolean invalid = false;

    /** 失效原因（invalid=true 时有效） */
    private String invalidReason;
}
