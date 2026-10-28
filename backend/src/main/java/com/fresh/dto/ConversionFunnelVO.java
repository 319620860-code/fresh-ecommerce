package com.fresh.dto;

import lombok.Data;

/**
 * 转化率漏斗（P1-3 访问→加购→下单）：基于 user_behavior 去重人数 + 下单口径样本量披露。
 */
@Data
public class ConversionFunnelVO {

    /** 统计窗口（天） */
    private int windowDays;

    /** 访问用户数（behavior_type=VIEW 去重） */
    private Long viewUsers;

    /** 加购用户数（behavior_type=CART 去重） */
    private Long cartUsers;

    /** 下单用户数（behavior_type=ORDER 去重） */
    private Long orderUsers;

    /** 活跃用户总数（任意行为去重） */
    private Long userCount;

    /** 访问→加购转化率（%） */
    private Double viewToCartRate;

    /** 加购→下单转化率（%） */
    private Double cartToOrderRate;

    /** 访问→下单整体转化率（%） */
    private Double viewToOrderRate;

    /** 口径说明（样本量披露：样本不足时不展示比率，前端提示样本不足） */
    private String sampleNote;
}
