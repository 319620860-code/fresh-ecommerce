package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 经营指标（管理端全平台 / 商家端单店共用同一套算法）。
 *
 * <p>分母为 0 的比率类字段返回 null，前端显示「—」。</p>
 */
@Data
public class OperatingMetricsVO {

    /** 今日有效支付订单数（PAID 及以上，按支付时间归属今日） */
    private Long todayPaidOrders;

    /** 今日净销售额（实付 - 部分退款 - 平台赔付） */
    private BigDecimal todayNetSales;

    /** 今日客单价 = 今日净销售额 ÷ 今日有效支付订单数；无单为 null */
    private BigDecimal todayAvgOrderValue;

    /** 临期货值：可售且 D-3 内到期批次的可用量 × 采购单价 */
    private BigDecimal nearExpiryValue;

    /** 待发货单量（status=PAID） */
    private Long pendingShipment;

    /** 近 30 天损耗成本金额（EXPIRE + DAMAGE + 历史 SCRAP） */
    private BigDecimal lossAmount;

    /** 近 30 天采购入库成本金额（PURCHASE_IN） */
    private BigDecimal purchaseAmount;

    /** 损耗率（%）= 损耗金额 ÷ 采购入库金额；采购为 0 时为 null */
    private BigDecimal lossRate;

    /** 呆滞库存商品数（库存 > 0 且近 30 天无销售出库） */
    private Long slowMovingSkuCount;

    /** 呆滞库存占用金额（库存 × 成本价） */
    private BigDecimal slowMovingStockValue;
}
