package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商家提现申请（P3-2）。
 *
 * <p>状态机：APPLIED（已冻结）→ PAID（打款，扣减冻结额）或 REJECTED（解冻退回余额）。
 * 申请时即把金额从 balance 移到 frozen_balance，避免同笔钱被重复提现。</p>
 */
@Data
@TableName("merchant_withdrawal")
public class MerchantWithdrawal {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 提现单号（W + 时间戳 + 随机） */
    private String withdrawalNo;

    private Long merchantId;

    private BigDecimal amount;

    /** APPLIED-审核中 PAID-已打款 REJECTED-已驳回 */
    private String status;

    private String remark;

    private String auditRemark;

    private LocalDateTime applyTime;

    private LocalDateTime auditTime;

    /** 银行流水号（平台打款凭证，商家侧可见） */
    private String bankSerialNo;

    /** 银行回单图片 URL */
    private String receiptUrl;

    /** 实际打款时间 */
    private LocalDateTime paidAt;

    private LocalDateTime createdAt;

    /** 打款收款账户快照（非表字段，列表接口从 merchant.withdraw_account 填充，管理端打款展示用） */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private String payeeAccount;
}
