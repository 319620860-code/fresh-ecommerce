package com.fresh.dto;

import lombok.Data;

/**
 * 复购率对比视图（复购留存抓手显性化 6c）：
 * 把「会员 7.7 vs 普通 4.6 次/月」这类复购差异变成评委/用户可感知的指标。
 *
 * <p>口径：统计窗口内（默认 90 天）按用户聚合订单数，「复购次数 = 订单数 − 1」（首单不算复购），
 * 再按会员等级分层（member_level_id &gt; 1 为付费会员，否则为普通用户）求人均月均复购。</p>
 */
@Data
public class RepurchaseCompareVO {

    /** 统计窗口（天） */
    private Integer windowDays = 90;

    /** 会员月均复购次数（保留 1 位小数） */
    private Double memberMonthlyRepurchase;

    /** 普通用户月均复购次数（保留 1 位小数） */
    private Double normalMonthlyRepurchase;

    /** 会员相当于普通用户的倍数（保留 1 位小数） */
    private Double ratio;

    /** 窗口内有消费的会员数 */
    private Long memberUsers;

    /** 窗口内有消费的普通用户数 */
    private Long normalUsers;

    /** 会员窗口内人均复购次数（非月均，用于个人卡片对比） */
    private Double memberAvgRepurchase;

    /** 会员复购率（%，窗口内下单 ≥2 次的会员 / 有支付会员） */
    private Double memberRepurchaseRate;

    /** 普通用户复购率（%，口径同上） */
    private Double normalRepurchaseRate;

    /** 窗口内复购（下单 ≥2 次）的会员数 */
    private Long memberRepeatBuyers;

    /** 窗口内复购（下单 ≥2 次）的普通用户数 */
    private Long normalRepeatBuyers;

    /** 会员均值样本量（= memberUsers） */
    private Long sampleSize;

    /** 展示平台均值所需的最小样本量 */
    private Integer minSampleSize = 5;

    /** 一句话文案（前端直接展示），如「会员月均复购 7.7 次，是普通用户（4.6 次）的 1.7 倍」 */
    private String label;
}
