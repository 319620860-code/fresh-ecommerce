package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 可领优惠券视图（含当前用户领取情况）。
 */
@Data
public class CouponTemplateVO {
    private Long id;
    private String templateCode;
    private String name;
    /** 模板启用状态：1-启用 0-停用（管理端列表据此显示上/下架） */
    private Integer status;
    private String type;
    private BigDecimal threshold;
    private BigDecimal amount;
    private BigDecimal discountRate;
    private BigDecimal discountCap;
    private Integer perLimit;
    private Integer totalCount;
    private Integer claimedCount;
    private Integer validDays;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    /** 当前用户已领取该模板张数 */
    private Integer claimedByMe;
    /** 当前用户还可领取张数（perLimit - claimedByMe，库存不足则取较小值） */
    private Integer claimableLeft;
    /** 会员等级定向：0-全部用户 2-银卡及以上 3-金卡及以上 */
    private Integer memberLevelId;
    /** 适用范围：ALL-全场 CATEGORY-指定分类 PRODUCT-指定商品（规则前置展示） */
    private String scope;
    /** 适用分类/商品 id，逗号分隔 */
    private String scopeIds;
    /** 当前用户等级不足、券被锁定（仅展示引导升级，不可领取） */
    private Boolean levelLocked;
}
