package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 库存流水（进销存「账」）：每一次库存变动都记一条，来源可追溯。
 */
@Data
@TableName("stock_log")
public class StockLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 商家 merchant.id */
    private Long merchantId;

    /** 商品 product.id */
    private Long productId;

    /** 批次 product_batch.id（批次级追溯；下单跨批次时以 order_item_batch 为准） */
    private Long batchId;

    /** 变动数量（正=入库，负=出库） */
    private Integer changeQty;

    /** 变动前库存 */
    private Integer beforeStock;

    /** 变动后库存 */
    private Integer afterStock;

    /** 业务类型：ORDER_RESERVE-下单预占 ORDER_CANCEL-取消回补 PURCHASE_IN-采购入库 MANUAL-后台调整 */
    private String bizType;

    /** 业务单号（订单号/采购单号） */
    private String bizNo;

    /** 备注 */
    private String remark;

    /**
     * 报损原因码：INCOMING_QUALITY-来货质量 STORAGE-仓储问题 SLOW_SHELF-陈列滞销
     * OVER_ORDER-订货过量 CUSTOMER-顾客损耗；null 表示历史流水或系统自动报废，
     * 聚合损耗结构时单列"未标注原因"，不混进五类。
     */
    private String reasonCode;

    /** 操作人 user.id */
    private Long operatorId;

    private LocalDateTime createdAt;
}
