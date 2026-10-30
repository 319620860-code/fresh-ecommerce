package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 卡密兑换结果 */
@Data
public class CardKeyRedeemVO {
    private String code;
    /** MEMBER / POINTS / COUPON */
    private String benefitType;
    /** 到账说明，前端直接展示 */
    private String text;
    /** MEMBER：兑换后的会员到期时间 */
    private LocalDateTime memberExpireAt;
    /** POINTS：到账积分 */
    private Integer points;
    /** COUPON：发放到券包的券码 */
    private String couponCode;
}
