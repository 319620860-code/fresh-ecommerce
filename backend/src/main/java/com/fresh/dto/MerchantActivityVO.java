package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商家视角的活动视图（秒杀 / 预售统一封装，type 区分）。
 */
@Data
public class MerchantActivityVO {

    private Long id;
    /** SECKILL / PRESALE */
    private String type;
    private Long productId;
    private String productName;
    private String productImage;
    private String title;
    /** 活动价（秒杀价 / 预售价） */
    private BigDecimal price;
    /** 剩余库存 */
    private Integer stock;
    private Integer limitPerUser;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    /** 预售发货时间（秒杀为 null） */
    private LocalDateTime deliveryTime;
    /** 1-启用 0-停用 */
    private Integer status;
    /** 进行中 / 即将开始 / 已结束（由时间实时计算） */
    private String activityStatus;
    /** 活动来源：solar-term-节气推荐采纳（前端据此显示「节气」角标与 SOLAR 筛选）；NULL-自建/种子 */
    private String source;
    private LocalDateTime createdAt;
}
