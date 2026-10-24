package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 商家经营概览。
 */
@Data
public class BusinessOverviewVO {

    /** 今日订单数（已支付及以上） */
    private Long todayOrderCount;

    /** 今日销售额 */
    private BigDecimal todaySales;

    /** 商品总数 */
    private Long totalProducts;

    /** 在售商品数 */
    private Long onSaleProducts;

    /** 库存预警数（低于阈值） */
    private Long lowStockCount;

    /** 待发货订单数（已支付待发货） */
    private Long pendingShipOrders;

    /** 订单状态分布 */
    private Map<String, Long> statusCounts;
}
