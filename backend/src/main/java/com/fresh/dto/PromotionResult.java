package com.fresh.dto;

import com.fresh.entity.UserCoupon;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 优惠计算结果（会员价 / 优惠券 / 积分 叠加引擎输出）。
 * payable 为「商品侧」应付（不含运费），运费由下单链路另行计算。
 */
@Data
public class PromotionResult {
    /** 会员价后商品总额 */
    private BigDecimal productTotal;
    /** 会员折扣抵扣金额 */
    private BigDecimal memberDiscount;
    /** 优惠券抵扣金额 */
    private BigDecimal couponDiscount;
    /** 使用的积分数量 */
    private Integer pointsUsed;
    /** 积分抵扣金额 */
    private BigDecimal pointsDiscount;
    /** 商品侧应付 = productTotal - memberDiscount - couponDiscount - pointsDiscount */
    private BigDecimal payable;
    /** 会员折扣率（用于前端展示「X 折」） */
    private BigDecimal memberRate;
    /** 每个商品的会员价后单价（用于回填订单明细成交价） */
    private Map<Long, BigDecimal> perItemPrice;
    /** 每个规格的会员价后单价（specId -> 单价；多规格同商品时避免按 productId 覆盖） */
    private Map<Long, BigDecimal> perSpecPrice;
    /** 命中的用户券（单券兼容字段，多券时取第一张；未命中为 null） */
    private UserCoupon usedCoupon;

    /** 实际核销的用户券列表（多券叠加：同类取最优一张，不同类型可叠加） */
    private java.util.List<UserCoupon> usedCoupons;

    /** 当前订单可用的用户券列表（供前端选择器） */
    private java.util.List<UserCouponVO> availableCoupons;

    /** 结算商家（首个商品所属商家）自设营业开始 "HH:mm"（R-14 对齐：供前端非营业时段提示） */
    private String merchantBusinessStart;
    /** 结算商家自设营业结束 "HH:mm" */
    private String merchantBusinessEnd;
}
