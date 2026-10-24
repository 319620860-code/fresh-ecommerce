package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 采购入库单（进销存「进」环节）：商家采购 → 入库加库存。
 * status: PENDING-待入库 / STOCKED-已入库 / CANCELLED-已作废
 */
@Data
@TableName("purchase_order")
public class PurchaseOrder {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 采购单号 */
    private String purchaseNo;

    /** 商家 merchant.id */
    private Long merchantId;

    /** 商品 product.id */
    private Long productId;

    /** 采购数量 */
    private Integer quantity;

    /** 累计已退货数量（≤ quantity，仅 STOCKED 后可退） */
    private Integer returnedQty;

    /** 供应商 supplier.id（联动供应商档案） */
    private Long supplierId;

    /** 供应商名称（下单时快照） */
    private String supplier;

    /** 采购单价 */
    private BigDecimal unitPrice;

    /** 批次号（生鲜批次管理） */
    private String batchNo;

    /** 生产/采摘日期（批次级） */
    private LocalDateTime producedAt;

    /** 到期日期（批次级保质期，驱动临期预警） */
    private LocalDateTime expiresAt;

    /** 状态：PENDING-待入库 STOCKED-已入库 CANCELLED-已作废 */
    private String status;

    /** 备注 */
    private String remark;

    private LocalDateTime createdAt;

    /** 入库时间 */
    private LocalDateTime stockedAt;
}
