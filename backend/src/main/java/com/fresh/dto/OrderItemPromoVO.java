package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 订单行逐项优惠归属明细 VO（P3-C3）。
 */
@Data
public class OrderItemPromoVO {

    /** 优惠类型：MEMBER/COUPON/SECKILL/NEAR_EXPIRY */
    private String promoType;

    /** 来源单据 id：NEAR_EXPIRY→discount_reminder.id，COUPON→user_coupon.id；
     *  MEMBER/SECKILL 无单据可指，为 NULL */
    private Long promoRefId;

    /** 该类型在本行的抵扣金额 */
    private BigDecimal discountAmount;

    /** 展示顺序 */
    private Integer sortNo;
}
