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
 * <p>状态机：APPLIED（已冻结）→ PROCESSING（线上转账受理中）→ PAID（确认成功，扣减冻结额）
 * 或 FAILED（确认失败，冻结额退回余额）；APPLIED 也可直接 → PAID（线下打款）或 REJECTED（解冻）。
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

    /** APPLIED-待审核 PROCESSING-转账受理中 PAID-已打款 FAILED-转账失败 REJECTED-已驳回 */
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

    /** 打款渠道：OFFLINE-线下打款 ALIPAY_TRANSFER-支付宝单笔转账 */
    private String channel;

    /** 支付宝转账单号（order_id） */
    private String channelOrderId;

    /** 渠道侧状态快照：SUCCESS/DEALING/FAIL/UNKNOWN */
    private String channelStatus;

    /** 渠道结果确认时间 */
    private LocalDateTime confirmTime;

    /** 转账结果确认重试次数 */
    private Integer retryCount;

    /** 下次结果确认时间（指数退避） */
    private LocalDateTime nextRetryAt;

    /** 渠道失败原因/异常摘要 */
    private String failReason;

    /** 乐观锁版本号（每次状态变更 +1） */
    private Integer version;

    /** 审核操作人 user.id */
    private Long auditorId;

    private LocalDateTime createdAt;

    /** 打款收款账户快照（非表字段，列表接口从 merchant.withdraw_account 填充，管理端打款展示用） */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private String payeeAccount;
}
