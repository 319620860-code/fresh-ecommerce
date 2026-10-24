package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 商品评价汇总：平均分、总数、各星级数量。
 */
@Data
public class ReviewSummaryVO {

    /** 平均评分 */
    private BigDecimal avgRating;

    /** 评价总数 */
    private Long totalCount;

    /** 五星数量 */
    private Long star5;

    private Long star4;

    private Long star3;

    private Long star2;

    private Long star1;

    /** 好评率（4-5 星占比，百分比） */
    private Integer goodRate;
}
