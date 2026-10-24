package com.fresh.dto;

import lombok.Data;

/**
 * 用户消费排行（多表关联查询：user ⋈ order 分组聚合）。
 */
@Data
public class UserConsumeRankVO {

    private Long userId;

    private String username;

    private String nickname;

    /** 有效订单数 */
    private Long orderCount;

    /** 累计消费金额（元） */
    private java.math.BigDecimal totalAmount;

    /** 客单价（元） */
    private java.math.BigDecimal avgAmount;
}
