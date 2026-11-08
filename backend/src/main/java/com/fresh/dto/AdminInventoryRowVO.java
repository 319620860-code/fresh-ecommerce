package com.fresh.dto;

import lombok.Data;

import java.time.LocalDate;

/**
 * 平台管理端：库存总览的商品级聚合行。
 */
@Data
public class AdminInventoryRowVO {

    private Long productId;
    private String productName;
    private String productImage;

    private Long merchantId;
    private String merchantName;

    /** 商品库存（可售总量的权威值） */
    private Integer stock;

    /** 可售批次可用量合计 */
    private Integer sellableBatchQty;

    /** 临期批次数（D-3：今天 ~ 今天+3 天，且批次可售） */
    private Integer nearExpiryBatchCount;

    /** 缺货标记：库存 <= 0 */
    private Boolean outOfStock;

    /** 低库存标记：0 < 库存 <= 预警阈值 */
    private Boolean lowStock;

    /** 生效的预警阈值（商品未设置时取默认值） */
    private Integer alertThreshold;

    /** 商品最早到期日（批次口径） */
    private LocalDate expiryDate;

    /** 1-上架 0-下架 */
    private Integer status;
}
