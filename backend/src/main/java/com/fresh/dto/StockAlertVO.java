package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 库存预警 VO（含商品信息）。
 */
@Data
public class StockAlertVO {

    private Long id;

    private Long productId;

    private String productName;

    private String productImage;

    /** 预警类型：LOW_STOCK-低库存 EXPIRING-临期 */
    private String alertType;

    private String alertTypeText;

    /** 备注（临期预警的距离到期天数等） */
    private String remark;

    private Integer alertThreshold;

    private Integer currentStock;

    /** 状态：PENDING-待处理 HANDLED-已处理 IGNORED-已忽略 */
    private String status;

    private String statusText;

    /** 近 14 天日均销量（来自 sales_daily，联动销量预测） */
    private Double avgDaily;

    /** 按日均预测的预计可售天数 */
    private Double daysToStockout;

    /** 未来 7 天预测需求（件） */
    private Double forecastDemand;

    /** 断货提示文案（如「预计 4 天后缺货」） */
    private String stockoutHint;

    private LocalDateTime createdAt;
}
