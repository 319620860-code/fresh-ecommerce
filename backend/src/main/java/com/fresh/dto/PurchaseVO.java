package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 采购入库单 VO（含商品快照与状态文案） */
@Data
public class PurchaseVO {

    private Long id;
    private String purchaseNo;
    private Long productId;
    private String productName;
    private String productImage;
    private Integer quantity;
    /** 累计已退货数量（仅已入库单有意义） */
    private Integer returnedQty;
    private Long supplierId;
    private String supplier;
    private BigDecimal unitPrice;
    /** 采购金额 = unitPrice × quantity（入库/计划成本） */
    private BigDecimal amount;
    /** 批次号 */
    private String batchNo;
    /** 生产日期 */
    private LocalDateTime producedAt;
    /** 到期日期 */
    private LocalDateTime expiresAt;
    private String status;
    private String statusText;
    private String remark;
    private LocalDateTime createdAt;
    private LocalDateTime stockedAt;
}
