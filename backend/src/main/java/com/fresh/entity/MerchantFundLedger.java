package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商家资金流水：提现冻结/解冻、打款出账/失败回退、退款冲回、平台垫付。
 *
 * <p>唯一键 (biz_type, biz_no) 保证同一业务事件只记一笔；amount 恒为正数，
 * 资金方向由 biz_type 表达，balance_after / frozen_after 为记账后快照。</p>
 */
@Data
@TableName("merchant_fund_ledger")
public class MerchantFundLedger {

    public static final String FREEZE = "FREEZE";
    public static final String UNFREEZE = "UNFREEZE";
    public static final String PAYOUT = "PAYOUT";
    public static final String PAYOUT_FAIL = "PAYOUT_FAIL";
    public static final String REVERSE = "REVERSE";
    public static final String PLATFORM_ADVANCE = "PLATFORM_ADVANCE";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long merchantId;

    /** FREEZE/UNFREEZE/PAYOUT/PAYOUT_FAIL/REVERSE/PLATFORM_ADVANCE */
    private String bizType;

    /** 本笔发生额（正数） */
    private BigDecimal amount;

    /** 业务幂等号：提现单号 / 订单号:退款单号 */
    private String bizNo;

    /** 记账后可提现余额快照 */
    private BigDecimal balanceAfter;

    /** 记账后冻结额快照 */
    private BigDecimal frozenAfter;

    private String remark;

    private LocalDateTime createdAt;
}
