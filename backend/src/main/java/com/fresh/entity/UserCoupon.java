package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户券包（用户领取后的优惠券实例）。
 */
@Data
@TableName("user_coupon")
public class UserCoupon {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 用户 user.id */
    private Long userId;

    /** 优惠券模板 coupon_template.id */
    private Long templateId;

    /** 券码 */
    private String couponCode;

    /** 状态：UNUSED-未使用 USED-已使用 EXPIRED-已过期 */
    private String status;

    /** 领取时间 */
    private LocalDateTime claimedAt;

    /** 过期时间 */
    private LocalDateTime expireAt;

    /** 使用时间 */
    private LocalDateTime usedAt;

    /** 核销订单号 */
    private String orderNo;
    /** 领取设备指纹（新人券设备维度限领） */
    private String deviceId;

    private LocalDateTime createdAt;
}
