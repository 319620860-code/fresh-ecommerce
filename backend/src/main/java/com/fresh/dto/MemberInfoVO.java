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
}
