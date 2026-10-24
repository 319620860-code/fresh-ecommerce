package com.fresh.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 平台端新建优惠券模板表单（会员等级定向：0 全部用户 / 2 银卡及以上 / 3 金卡及以上）。
 */
@Data
public class AdminCouponForm {

    @NotBlank(message = "请填写券名称")
    @Size(max = 30, message = "券名称不能超过 30 字")
    private String name;

    /** FULL_REDUCTION-满减 DISCOUNT-折扣 */
    @Pattern(regexp = "FULL_REDUCTION|DISCOUNT", message = "券类型不合法")
    private String type = "FULL_REDUCTION";

    /** 使用门槛（0=无门槛） */
    @DecimalMin(value = "0", message = "使用门槛不能为负")
    private BigDecimal threshold = BigDecimal.ZERO;

    /** 满减面额 */
    @DecimalMin(value = "0.5", message = "面额必须大于 0")
    private BigDecimal amount = BigDecimal.ZERO;

    /** 折扣率（type=DISCOUNT 使用） */
    @DecimalMin(value = "0.5", message = "折扣率不能低于 5 折")
    @DecimalMax(value = "0.99", message = "折扣率不能高于 9.9 折")
    private BigDecimal discountRate;

    /** 折扣封顶金额（type=DISCOUNT 使用） */
    @DecimalMin(value = "1", message = "封顶金额至少 1 元")
    private BigDecimal discountCap;

    /** 会员等级定向：0/2/3 */
    @Min(value = 0, message = "会员等级不合法")
    @Max(value = 3, message = "会员等级不合法")
    private Integer memberLevelId = 0;

    /** 适用范围：ALL-全场 CATEGORY-指定分类 PRODUCT-指定商品（R-05 修复新增） */
    @Pattern(regexp = "ALL|CATEGORY|PRODUCT", message = "适用范围不合法")
    private String scope = "ALL";

    /** 适用分类/商品 id，逗号分隔；scope=ALL 时为空 */
    @Size(max = 500, message = "适用范围过长")
    private String scopeIds;

    @Min(value = 1, message = "每人限领至少 1 张")
    @Max(value = 10, message = "每人限领最多 10 张")
    private Integer perLimit = 1;

    @Min(value = 1, message = "发放总量至少 1 张")
    @Max(value = 99999, message = "发放总量过大")
    private Integer totalCount = 1000;

    @Min(value = 1, message = "有效期至少 1 天")
    @Max(value = 365, message = "有效期最长 365 天")
    private Integer validDays = 30;
}
