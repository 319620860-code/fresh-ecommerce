package com.fresh.dto;

import lombok.Data;

/**
 * 商品损耗统计（多表关联查询：product LEFT JOIN stock_log，含 CASE WHEN 分类聚合与损耗率）。
 */
@Data
public class ProductLossVO {

    private Long productId;

    private String productName;

    /** 损耗数量（DAMAGE + EXPIRE） */
    private Long lossQty;

    /**
     * 入库总量（库存守恒口径：当前库存 + 累计出库量）。
     * 商品存量可能来自期初盘点而非采购流程，故不能只用采购入库量作分母。
     */
    private Long inQty;

    /** 损耗率（%）= 损耗 / 入库总量，对齐行业口径（叮咚 1.5%、行业平均 8%） */
    private java.math.BigDecimal lossRate;
}
