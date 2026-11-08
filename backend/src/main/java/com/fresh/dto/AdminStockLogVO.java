package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台管理端：库存流水行（按时间倒序分页）。
 */
@Data
public class AdminStockLogVO {

    private Long id;
    private Long batchId;

    /** 变动数量：正=入库，负=出库 */
    private Integer changeQty;
    private Integer beforeStock;
    private Integer afterStock;

    private String bizType;
    private String bizTypeText;
    private String bizNo;

    private String remark;
    private String reasonCode;

    private Long operatorId;
    private String operatorName;

    private LocalDateTime createdAt;
}
