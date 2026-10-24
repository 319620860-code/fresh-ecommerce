package com.fresh.dto;

import lombok.Data;

/**
 * 商品评价分页结果：汇总 + 评价列表。
 */
@Data
public class ProductReviewPageVO {

    private ReviewSummaryVO summary;

    private java.util.List<ReviewVO> records;

    private Long total;
}
