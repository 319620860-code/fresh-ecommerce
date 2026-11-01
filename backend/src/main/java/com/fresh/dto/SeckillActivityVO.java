package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 秒杀活动 VO（含商品快照、进度、倒计时）。
 */
@Data
public class SeckillActivityVO {

    private Long id;

    private String title;

    private Long productId;

    private String productName;

    private String productSubtitle;

    private String productImage;

    /** 商品原价 */
    private BigDecimal originalPrice;

    /** 秒杀价 */
    private BigDecimal seckillPrice;

    /** 已抢数量（按秒杀订单数统计） */
    private Integer soldCount;

    /** 剩余秒杀库存 */
    private Integer seckillStock;

    /** 抢购进度百分比 0-100 */
    private Integer progressPercent;

    /** 每人限购数量 */
    private Integer limitPerUser;

    private LocalDateTime startTime;

    private LocalDateTime endTime;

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

    /** 当前用户已抢数量（未登录为 0；只统计未取消订单） */
    private Integer myKilledCount;

    /**
     * 活动来源：solar-term-商家采纳「节气推荐」生成，NULL-商家自建或演示种子。
     *
     * <p>C 端要能认出「这是节气专场」——卡片角标与专场页都按这个字段判，
     * 不猜标题里有没有节气名（标题商家可改，据此判类会随改名漂移）。
     * 与演示镜像 {@code routes/activity.js} 的 {@code source} 同口径。</p>
     */
    private String source;
}
