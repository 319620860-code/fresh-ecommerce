package com.fresh.dto;

import lombok.Data;

/**
 * 分类销售占比（多表关联查询：order_item ⋈ order ⋈ product ⋈ category）。
 */
@Data
public class CategorySalesVO {

    private Long categoryId;

    private String categoryName;

    /** 涉及订单数（去重） */
    private Long orderCount;

    /** 销量（件） */
    private Long soldQty;

    /** 销售额（元） */
    private java.math.BigDecimal salesAmount;
}
