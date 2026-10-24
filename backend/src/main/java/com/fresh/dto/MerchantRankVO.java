package com.fresh.dto;

import lombok.Data;

/**
 * 商家经营排行（多表关联查询：merchant LEFT JOIN order LEFT JOIN order_item，含商品数子查询）。
 */
@Data
public class MerchantRankVO {

    private Long merchantId;

    private String shopName;

    /** 有效订单数（已支付及以上） */
    private Long orderCount;

    /** 销售额（元） */
    private java.math.BigDecimal salesAmount;

    /** 在售商品数（子查询统计） */
    private Long productCount;
}
