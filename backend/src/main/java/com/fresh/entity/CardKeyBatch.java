package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 卡密批次：定义一码一用的权益内容与有效期 */
@Data
@TableName("card_key_batch")
public class CardKeyBatch {

    @TableId(type = IdType.AUTO)
    private Long id;
    /** 批次号，业务唯一键 */
    private String batchNo;
    private String name;
    /** MEMBER-付费会员 POINTS-积分 COUPON-优惠券 */
    private String benefitType;
    private Long memberLevelId;
    private Integer durationDays;
    private Integer points;
    private Long couponTemplateId;
    private String codePrefix;
    private Integer quantity;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private String remark;
    /** 1-启用 0-停用（停用后整批不可兑换） */
    private Integer status;
    private Long createdBy;
    private LocalDateTime createdAt;
}
