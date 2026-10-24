package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 采购统计 VO：
 *  - 金额汇总（已入库/待入库/已作废）
 *  - 各状态单数
 *  - 供应商供货排行（按采购金额）
 *  - 近 30 天采购金额趋势
 */
@Data
public class PurchaseStatsVO {

    /** 已入库采购金额合计（实际成本） */
    private BigDecimal totalAmount;
    /** 待入库采购金额合计（计划成本） */
    private BigDecimal pendingAmount;
    /** 已作废采购金额合计 */
    private BigDecimal cancelledAmount;
    private Integer pendingCount;
    private Integer stockedCount;
    private Integer cancelledCount;

    private List<SupplierStat> supplierRank;
    private List<TrendPoint> trend;

    @Data
    public static class SupplierStat {
        private Long supplierId;
        private String supplierName;
        private BigDecimal amount;
        private Integer count;
    }

    @Data
    public static class TrendPoint {
        private String date;
        private BigDecimal amount;
    }
}
