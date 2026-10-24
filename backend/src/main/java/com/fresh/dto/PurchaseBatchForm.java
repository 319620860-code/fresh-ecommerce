package com.fresh.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 批量建单表单：一次提交多行商品明细，供应商/备注批内共享。
 */
@Data
public class PurchaseBatchForm {

    @NotEmpty(message = "请至少添加一行采购明细")
    @Size(max = 20, message = "单次最多提交 20 行采购明细")
    @Valid
    private List<Item> items;

    /** 供应商 ID（批内共享，可选） */
    private Long supplierId;

    /** 供应商名称（自由文本兜底） */
    private String supplier;

    /** 备注（批内共享） */
    private String remark;

    @Data
    public static class Item {
        private Long productId;
        private Integer quantity;
        private BigDecimal unitPrice;
        /** 批次号（可选） */
        private String batchNo;
        private LocalDateTime producedAt;
        private LocalDateTime expiresAt;
    }
}
