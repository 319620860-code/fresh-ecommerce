package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 平台管理端：批次明细行。
 */
@Data
public class AdminBatchVO {

    private Long id;
    private String batchNo;

    /** 采购单价（批次入库单价） */
    private BigDecimal unitCost;

    /** 入库时间（批次创建时间） */
    private LocalDateTime stockedAt;

    private LocalDate expiresAt;

    /** 入库总量 */
    private Integer quantity;

    /** 可用量 */
    private Integer availableQty;

    /** 已售/已出库量 = 入库总量 - 可用量 */
    private Integer soldQty;

    /** 距到期天数（负数=已过期，null=无到期日） */
    private Integer daysLeft;

    /** 1-可售 0-已报废（已耗尽） */
    private Integer status;

    /** 可售 / 已过期 / 已报废 */
    private String statusText;
}
