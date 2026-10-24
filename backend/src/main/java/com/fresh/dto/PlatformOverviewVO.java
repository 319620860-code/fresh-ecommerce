package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 平台运营总览（管理端）。
 */
@Data
public class PlatformOverviewVO {

    private Long totalUsers;

    private Long totalMerchants;

    private Long approvedMerchants;

    private Long pendingMerchants;

    private Long totalProducts;

    private Long totalOrders;

    /** 累计销售额（已支付及以上） */
    private BigDecimal totalSales;

    /** 今日订单数 */
    private Long todayOrders;

    /** 今日销售额 */
    private BigDecimal todaySales;
}
