package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户表：消费者、商家、平台管理员统一账号体系，用 role 区分。
 */
@Data
@TableName("user")
public class User {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 登录用户名，唯一 */
    private String username;

    /** BCrypt 加密后的密码 */
    private String password;

    private String nickname;

    private String phone;

    private String email;

    private String avatar;

    /** 角色：USER-消费者 MERCHANT-商家 ADMIN-平台管理员 */
    private String role;

    /** 状态：1-正常 0-禁用 */
    private Integer status;

    /** 注销时间（status=2 时有值；个保法「删除权」留痕，订单凭证按法定期限保留） */
    private LocalDateTime deactivatedAt;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    /** 积分余额 */
    private Long points;

    /** 会员成长值 */
    private Integer growth;

    /** 会员等级 member_level.id */
    private Long memberLevelId;

    /** 卡密激活的付费会员等级 member_level.id（NULL=非付费会员） */
    private Long paidLevelId;

    /** 付费会员到期时间；生效条件= paidLevelId 非空 AND 未到期 */
    private LocalDateTime memberExpireAt;

    /** 默认支付渠道：ALIPAY/WECHAT/UNIONPAY，NULL 表示跟随系统默认（第一个可用渠道） */
    private String paymentChannel;

    /** 是否免密自动发起支付：1-是 0-否 */
    private Integer paymentAutoPay;
}
