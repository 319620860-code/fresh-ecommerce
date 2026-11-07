package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 竞品 SKU 样本快照（只读；样本不等于全量）。
 */
@Data
@TableName("comp_sku_snapshot")
public class CompetitorSkuSnapshot {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long batchId;

    private String competitor;

    /** 抓取来源门店 */
    private String storeName;

    private String categoryName;

    private String skuName;

    private String specText;

    private BigDecimal price;

    private BigDecimal originalPrice;

    private LocalDateTime capturedAt;
}
