package com.fresh.service;

import com.fresh.dto.MerchantFundVO;
import com.fresh.entity.MerchantSettlement;
import com.fresh.entity.MerchantWithdrawal;
import com.fresh.entity.Order;

import java.math.BigDecimal;
import java.util.List;

/**
 * 商家资金：结算入账 / 退款冲回 / 提现（P3-2）。
 *
 * <p>资金链路：订单<b>确认收货</b>时结算入账（实付 - 已退款）× (1 - 佣金率) 计入可提现余额；
 * 已结算订单发生退款时按同比例冲回。提现申请即冻结，审核通过才真正扣减。</p>
 *
 * <p>幂等：结算与冲回都靠 {@code merchant_settlement} 的
 * {@code (order_no, type, refund_no)} 唯一键——重复确认收货不会重复入账，
 * 同一退款单不会重复冲回。</p>
 */
public interface MerchantFundService {

    /**
     * 订单确认收货后结算入账（幂等；非 COMPLETED 状态直接忽略）。
     * 由用户手动确认收货与自动确认收货任务共同调用。
     */
    void settleOrder(Order order);

    /** 退款冲回（仅在该单已结算时产生负数流水，幂等） */
    void reverseOnRefund(Long merchantId, String orderNo, BigDecimal amount, String refundNo);

    /** 账户概览 */
    MerchantFundVO overview(Long merchantId);

    /** 结算流水（按时间倒序） */
    List<MerchantSettlement> settlements(Long merchantId, int limit);

    /** 提现申请（申请即冻结，余额不足拒绝） */
    MerchantWithdrawal applyWithdrawal(Long merchantId, BigDecimal amount, String remark);

    /** 我的提现记录 */
    List<MerchantWithdrawal> withdrawals(Long merchantId);

    /** 管理端：全部提现申请（status 可空） */
    List<MerchantWithdrawal> listWithdrawals(String status);

    /** 管理端：提现审核（PAID 扣冻结额 / REJECTED 解冻退回余额） */
    void auditWithdrawal(Long withdrawalId, boolean approve, String remark);

    /**
     * 管理端：提现审核并登记打款凭证。
     *
     * <p>打款模式自动选择：支付宝通道可用且商家已设置收款账户时，调
     * alipay.fund.trans.uni.transfer 实时转账（凭证自动登记支付宝转账单号）；
     * 否则走线下银企打款，要求传入 bankSerialNo。</p>
     *
     * @param bankSerialNo 银行流水号（线下打款模式必填；线上转账模式自动覆盖为支付宝转账单号）
     * @param receiptUrl   银行回单图片 URL（可空）
     */
    void auditWithdrawal(Long withdrawalId, boolean approve, String remark,
                         String bankSerialNo, String receiptUrl);

    /** 更新商家提现收款支付宝账号（登录账号或 2088 用户 ID） */
    void updateWithdrawAccount(Long merchantId, String account);
}
