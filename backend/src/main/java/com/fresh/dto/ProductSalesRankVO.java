package com.fresh.dto;

import lombok.Data;

/**
 * 商品销量排行（多表关联查询结果：order_item ⋈ order ⋈ product ⋈ category ⋈ merchant）。
 */
@Data
public class ProductSalesRankVO {

    private Long productId;

    private String productName;

    private String mainImage;

    /** 分类名（category 表关联） */
    private String categoryName;

    /** 所属店铺名（merchant 表关联） */
    private String merchantName;

    /** 累计销量（件） */
    private Long soldQty;

    /** 累计销售额（元） */
    private java.math.BigDecimal salesAmount;
}
