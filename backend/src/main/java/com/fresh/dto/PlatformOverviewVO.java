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

    /** 累计销售额（已支付及以上，毛额口径，保留给大盘看板） */
    private BigDecimal totalSales;

    /** 累计销售额毛额（= totalSales，显式字段，避免前端猜测口径） */
    private BigDecimal grossSales;

    /** 累计销售额净额（实付 − 部分退款 − 平台赔付），与商家结算可对账 */
    private BigDecimal netSales;

    /** 今日订单数（按支付时间归属，与商家看板同口径） */
    private Long todayOrders;

    /** 今日销售额（毛额） */
    private BigDecimal todaySales;

    /** 今日销售额（净额） */
    private BigDecimal todayNetSales;

    /** 今日有效支付订单数（排除取消/未支付，按支付时间归属今日） */
    private Long todayPaidOrders;

    /** 今日客单价 = 今日净销售额 ÷ 今日有效支付订单数；分母为 0 时返回 null */
    private BigDecimal todayAvgOrderValue;

    /** 临期货值：可售且 D-3 临期批次的 available_qty × unit_cost */
    private BigDecimal nearExpiryValue;

    /** 待发货单量（平台订单 status=PAID） */
    private Long pendingShipment;

    /** 近 30 天损耗成本金额（EXPIRE + SCRAP 流水 × 成本价） */
    private BigDecimal lossAmount;

    /** 近 30 天采购入库成本金额（PURCHASE_IN 流水 × 成本价） */
    private BigDecimal purchaseAmount;

    /** 损耗率（百分比）= lossAmount ÷ purchaseAmount；分母为 0 时返回 null */
    private BigDecimal lossRate;

    /** 呆滞库存 SKU 数：库存 > 0 且近 30 天无销售出库流水 */
    private Long slowMovingSkuCount;

    /** 呆滞库存货值：呆滞 SKU 的库存 × 成本价 */
    private BigDecimal slowMovingStockValue;
}
