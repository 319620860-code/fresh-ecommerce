package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 商品批次库存（生鲜 FEFO：先到期先出）。
 *
 * <p>{@code available_qty} 是批次级库存事实，商品 {@code stock} 为各批次合计；
 * {@code expires_at} 决定扣减顺序与到期报废范围。</p>
 */
@Data
@TableName("product_batch")
public class ProductBatch {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long merchantId;

    private Long productId;

    /** 来源采购单（期初/手工批次为空） */
    private Long purchaseId;

    /** 批次供应商（批次→供应商追溯） */
    private Long supplierId;

    /** 批次号 */
    private String batchNo;

    /** 累计入库数量 */
    private Integer quantity;

    /** 当前可用数量 */
    private Integer availableQty;

    /** 生产/采摘日期 */
    private LocalDate producedAt;

    /** 到期日期（FEFO 排序依据） */
    private LocalDate expiresAt;

    /** 批次入库单价 */
    private BigDecimal unitCost;

    /** 1-可用 0-已耗尽/已报废 */
    private Integer status;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
