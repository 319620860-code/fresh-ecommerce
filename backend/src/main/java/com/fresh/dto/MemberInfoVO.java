package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 会员中心信息视图。
 */
@Data
public class MemberInfoVO {
    private Long userId;
    private String nickname;
    private Long points;
    private Integer growth;
    private Long memberLevelId;
    private String levelName;
    private BigDecimal discountRate;
    private BigDecimal pointsRate;
    private String nextLevelName;
    private BigDecimal nextDiscountRate;
    private BigDecimal nextPointsRate;
    private Integer nextGrowthMin;
    /** 距下一等级还差多少成长值（已是最高等级则为 null） */
    private Integer gapToNext;

    /** 累计已省金额（D5 权益透明）：历史全部订单的会员折扣 + 优惠券抵扣合计 */
    private BigDecimal totalSaved;

    /** 本年度已省金额（D5）：当年订单的会员折扣 + 优惠券抵扣合计 */
    private BigDecimal savedThisYear;

    /** 累计省到钱的订单数（D5）：有会员折扣或券抵扣的订单数 */
    private Long savedOrderCount;

    /* ---------- 会员日（复购留存抓手 6b） ---------- */

    /** 会员日规则文案，如「每周三」 */
    private String memberDayLabel;

    /** 今天是否会员日 */
    private Boolean isMemberDay;

    /** 下一个会员日日期（yyyy-MM-dd；今天即会员日时为今天） */
    private String nextMemberDate;

    /** 距下一个会员日天数（今天即会员日则为 0） */
    private Integer daysToMemberDay;

    /** 会员日权益文案 */
    private String memberDayBenefit;

    /* ---------- 复购率差异可感知（6c） ---------- */

    /** 会员 vs 普通用户复购对比（近 90 天，与平台统计同口径） */
    private RepurchaseCompareVO repurchaseCompare;

    /** 我的近 90 天复购次数与平台会员均值（样本不足时前端只展示个人次数） */
    private MyRepurchaseVO myRepurchase;
}
