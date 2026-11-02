package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 商家资金账户概览（P3-2）。
 */
@Data
public class MerchantFundVO {

    private Long merchantId;

    private String shopName;

    /** 可提现余额 */
    private BigDecimal balance;

    /** 提现审核中冻结额 */
    private BigDecimal frozenBalance;

    /** 累计结算入账（净额，已扣佣金） */
    private BigDecimal totalSettled;

    /** 累计平台佣金 */
    private BigDecimal totalCommission;

    /** 累计已打款提现 */
    private BigDecimal totalWithdrawn;

    /** 当前平台佣金率（0.05 = 5%） */
    private BigDecimal commissionRate;

    /** 提现收款支付宝账号（为空提示商家设置，设置后审核通过自动转账） */
    private String withdrawAccount;
}
