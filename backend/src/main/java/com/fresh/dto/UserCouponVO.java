package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 用户券包视图（含模板信息）。
 */
@Data
public class UserCouponVO {
    private Long id;
    private Long templateId;
    private String name;
    private String type;
    private BigDecimal threshold;
    private BigDecimal amount;
    private BigDecimal discountRate;
    private BigDecimal discountCap;
    /** 适用范围：ALL-全场 CATEGORY-指定分类 PRODUCT-指定商品（R-05 修复后向前端透出，规则前置） */
    private String scope;
    /** 适用分类/商品 id，逗号分隔 */
    private String scopeIds;
    private String status;
    private String couponCode;
    private LocalDateTime claimedAt;
    private LocalDateTime expireAt;
}
