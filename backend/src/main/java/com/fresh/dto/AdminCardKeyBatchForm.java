package com.fresh.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 平台端新建卡密批次表单。批量生成数量与码有效期由服务端换算成批次起止时间，
 * 表单不直接传时间，避免前后端时区/格式歧义（与 AdminCouponForm 同一口径）。
 */
@Data
public class AdminCardKeyBatchForm {

    @NotBlank(message = "请填写批次号")
    @Pattern(regexp = "^[A-Za-z0-9_-]{4,32}$", message = "批次号只允许字母、数字、下划线和短横线，长度 4-32")
    private String batchNo;

    @NotBlank(message = "请填写批次名称")
    @Size(max = 30, message = "批次名称不能超过 30 字")
    private String name;

    /** MEMBER-付费会员 POINTS-积分 COUPON-优惠券 */
    @Pattern(regexp = "MEMBER|POINTS|COUPON", message = "权益类型不合法")
    private String benefitType = "MEMBER";

    /** MEMBER：激活的会员等级 member_level.id */
    @Min(value = 1, message = "会员等级不合法")
    private Long memberLevelId;

    /** MEMBER：有效天数 */
    @Min(value = 1, message = "会员天数至少 1 天")
    @Max(value = 3650, message = "会员天数最多 3650 天")
    private Integer durationDays;

    /** POINTS：发放积分数 */
    @Min(value = 1, message = "积分至少 1 分")
    @Max(value = 1000000, message = "单码积分过大")
    private Integer points;

    /** COUPON：券模板 coupon_template.id */
    private Long couponTemplateId;

    /** 码前缀，固定 3 位大写字母，保证兑换时可从裸码还原分组 */
    @Pattern(regexp = "^[A-Z]{3}$", message = "码前缀必须是 3 位大写字母")
    private String codePrefix = "VIP";

    @Min(value = 1, message = "生成数量至少 1 个")
    @Max(value = 2000, message = "单批最多生成 2000 个码")
    private Integer quantity = 50;

    @Min(value = 1, message = "码有效期至少 1 天")
    @Max(value = 3650, message = "码有效期最多 3650 天")
    private Integer validDays = 90;

    @Size(max = 100, message = "备注不能超过 100 字")
    private String remark;
}
