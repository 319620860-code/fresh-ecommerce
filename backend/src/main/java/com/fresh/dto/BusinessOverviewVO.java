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

    // ---------- 经营指标（与管理端共用 OperatingMetricsService，纯新增字段） ----------

    /** 今日有效支付订单数（按支付时间归属今日） */
    private Long todayPaidOrders;

    /** 今日净销售额（实付 - 部分退款 - 平台赔付） */
    private BigDecimal todayNetSales;

    /** 今日客单价；无单为 null，前端显示「—」 */
    private BigDecimal todayAvgOrderValue;

    /** 临期货值（可售且 D-3 内到期批次可用量 × 采购单价） */
    private BigDecimal nearExpiryValue;

    /** 近 30 天损耗成本金额 */
    private BigDecimal lossAmount;

    /** 近 30 天采购入库成本金额 */
    private BigDecimal purchaseAmount;

    /** 损耗率（%）；采购金额为 0 时为 null */
    private BigDecimal lossRate;

    /** 呆滞库存商品数 */
    private Long slowMovingSkuCount;

    /** 呆滞库存占用金额 */
    private BigDecimal slowMovingStockValue;

    // ---------- 工作台待办计数（商家维度） ----------

    /** 待处理售后工单数（PENDING） */
    private Long pendingAfterSaleCount;

    /** 待处理库存预警总数（PENDING，含低库存与临期） */
    private Long pendingAlertCount;

    /** 待处理临期预警数（PENDING EXPIRING） */
    private Long pendingExpiryAlertCount;

    /** 待处理低库存预警数（PENDING LOW_STOCK） */
    private Long pendingLowStockAlertCount;
}
