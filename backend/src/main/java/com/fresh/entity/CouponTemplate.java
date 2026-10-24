package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 优惠券模板（满减 / 折扣）。
 */
@Data
@TableName("coupon_template")
public class CouponTemplate {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 业务唯一码（幂等发券 / 演示数据） */
    private String templateCode;

    /** 券名称 */
    private String name;

    /** 类型：FULL_REDUCTION-满减 DISCOUNT-折扣 */
    private String type;

    /** 使用门槛（满 X 元可用） */
    private BigDecimal threshold;

    /** 满减面额（type=FULL_REDUCTION 使用） */
    private BigDecimal amount;

    /** 折扣率（type=DISCOUNT 使用，如 0.90 表示 9 折） */
    private BigDecimal discountRate;

    /** 折扣封顶金额（0=不封顶） */
    private BigDecimal discountCap;

    /** 发行总量（0=不限量） */
    private Integer totalCount;

    /** 已领取数量 */
    private Integer claimedCount;

    /** 每人限领张数 */
    private Integer perLimit;

    /** 适用范围：ALL-全场 CATEGORY-指定分类 PRODUCT-指定商品 */
    private String scope;

    /** 会员等级定向：0-全部用户 2-银卡及以上 3-金卡及以上 */
    private Integer memberLevelId;

    /** 适用分类/商品 id，逗号分隔（scope=ALL 为空） */
    private String scopeIds;

    /** 领券开始时间 */
    private LocalDateTime startTime;

    /** 领券结束时间 */
    private LocalDateTime endTime;

    /** 领取后有效天数 */
    private Integer validDays;

    /** 状态：1-启用 0-停用 */
    private Integer status;

    private LocalDateTime createdAt;
}
