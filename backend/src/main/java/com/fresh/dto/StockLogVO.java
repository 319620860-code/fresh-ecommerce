package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 库存流水 VO（含商品名，供商家端表格展示）。
 */
@Data
public class StockLogVO {

    private Long id;

    private Long productId;

    private String productName;

    /** 变动数量（正=入库，负=出库） */
    private Integer changeQty;

    private Integer beforeStock;

    private Integer afterStock;

    /** 业务类型：ORDER_RESERVE/ORDER_CANCEL/PURCHASE_IN/MANUAL */
    private String bizType;

    private String bizTypeText;

    private String bizNo;

    private String remark;

    private LocalDateTime createdAt;
}
