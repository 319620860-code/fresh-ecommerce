package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 预售活动 VO（含商品快照、进度、倒计时、预计发货时间）。
 */
@Data
public class PresaleActivityVO {

    private Long id;

    private String title;

    private Long productId;

    private String productName;

    private String productSubtitle;

    private String productImage;

    /** 商品原价 */
    private BigDecimal originalPrice;

    /** 预售价 */
    private BigDecimal presalePrice;

    /** 已预约数量 */
    private Integer soldCount;

    /** 剩余预售库存 */
    private Integer presaleStock;

    /** 预约进度百分比 0-100 */
    private Integer progressPercent;

    /** 每人限购数量 */
    private Integer limitPerUser;

    private LocalDateTime startTime;

    private LocalDateTime endTime;

    /** 预计发货时间 */
    private LocalDateTime deliveryTime;

    /** 活动状态：ONGOING-进行中 UPCOMING-即将开始 ENDED-已结束 */
    private String activityStatus;

    /** 状态文案 */
    private String statusText;

    /** 倒计时秒数（进行中=距结束，即将开始=距开始） */
    private Long remainSeconds;

    /** 商品新鲜度分级 */
    private String freshnessLevel;

    /** 是否冷链商品 */
    private Integer coldChainRequired;

    /** 当前用户已预约数量（未登录为 0；只统计未取消订单） */
    private Integer myReservedCount;
}
