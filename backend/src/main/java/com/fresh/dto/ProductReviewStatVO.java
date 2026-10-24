package com.fresh.dto;

import lombok.Data;

/**
 * 商品评价统计（多表关联查询：product LEFT JOIN review，含 CASE WHEN 好评统计）。
 */
@Data
public class ProductReviewStatVO {

    private Long productId;

    private String productName;

    /** 评价数 */
    private Long reviewCount;

    /** 平均评分 */
    private java.math.BigDecimal avgRating;

    /** 好评数（rating >= 4，CASE WHEN 统计） */
    private Long goodCount;
}
