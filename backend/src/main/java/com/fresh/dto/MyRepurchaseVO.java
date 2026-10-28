package com.fresh.dto;

import lombok.Data;

/**
 * 个人复购次数（复购留存抓手 6c）：让会员卡上的「复购」有明确归属和口径。
 */
@Data
public class MyRepurchaseVO {

    /** 统计窗口（天），默认 90 */
    private Integer windowDays = 90;

    /** 我的复购次数 = 窗口内已支付订单数 − 1（首单不算复购） */
    private Long count;

    /** 同窗口全平台会员人均复购次数（保留 1 位小数） */
    private Double memberAvg;

    /** 参与均值的会员样本数（窗口内有支付的会员数） */
    private Long sampleSize;

    /** 展示平台均值所需的最小样本量（不足时不展示，避免小样本误读） */
    private Integer minSampleSize = 5;

    /** 是否满足样本量、可展示「全平台会员平均」 */
    private Boolean showPlatformAvg;
}
