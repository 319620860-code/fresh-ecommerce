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
 * 同一退款单不会重复冲回；提现状态迁移用条件更新 CAS，
 * 资金流水 {@code merchant_fund_ledger} 的 {@code (biz_type, biz_no)} 唯一键兜底防重复记账。</p>
 *
 * <p>线上转账状态机：APPLIED →（审核通过，落打款意图）PROCESSING →（查单确认）
 * PAID（扣冻结 + PAYOUT 流水）或 FAILED（冻结退回 + PAYOUT_FAIL 流水 + 告警）。
 * 查询本身失败（网络/超时/权限）不得判失败，保持 PROCESSING 并指数退避重试；
 * 重试沿用同一 out_biz_no（渠道侧幂等）。</p>
 */
public interface MerchantFundService {

    /**
     * 订单确认收货后结算入账（幂等；非 COMPLETED 状态直接忽略）。
     * 由用户手动确认收货与自动确认收货任务共同调用。
     */
    void settleOrder(Order order);

    /** 退款冲回（仅在该单已结算时产生负数流水，幂等；余额不足部分记平台垫付流水） */
    void reverseOnRefund(Long merchantId, String orderNo, BigDecimal amount, String refundNo);

    /**
     * 售后赔付冲回（仅在该单已结算时产生负数流水，幂等）。
     * 赔付由商家承担，避免只记平台支出而商家仍按原实付额结算；
     * 未结算订单无需调用，{@link #settleOrder} 会在结算时直接扣减赔付。
     */
    void reverseOnCompensation(Long merchantId, String orderNo, BigDecimal amount, String compensationNo);

    /** 账户概览 */
    MerchantFundVO overview(Long merchantId);

    /** 结算流水（按时间倒序） */
    List<MerchantSettlement> settlements(Long merchantId, int limit);

    /** 提现申请（申请即冻结；受单笔/日累计/日次数风控限制） */
    MerchantWithdrawal applyWithdrawal(Long merchantId, BigDecimal amount, String remark);

    /** 我的提现记录 */
    List<MerchantWithdrawal> withdrawals(Long merchantId);

    /** 管理端：全部提现申请（status 可空） */
    List<MerchantWithdrawal> listWithdrawals(String status);

    /**
     * 管理端：提现审核并登记打款凭证。
     *
     * <p>打款模式自动选择：管理员显式给了流水号 → 线下打款；否则支付宝通道可用
     * （开关打开 + 证书就绪 + 商家已设置收款账号）→ 线上单笔转账（先落 PROCESSING 再调渠道，
     * 结果由查询确认，不会在渠道未确认时直接判成功/失败）；其余 → 线下打款，必须登记流水号。</p>
     *
     * @param bankSerialNo 银行流水号（线下打款模式必填；线上转账自动登记支付宝转账单号）
     * @param receiptUrl   银行回单图片 URL（可空）
     * @param auditorId    审核操作人 user.id（可空）
     */
    void auditWithdrawal(Long withdrawalId, boolean approve, String remark,
                         String bankSerialNo, String receiptUrl, Long auditorId);

    /**
     * 管理端：主动查询线上转账结果并落库，返回最新提现单。
     * 查询失败（网络/超时）不改变状态，只更新退避信息。
     */
    MerchantWithdrawal queryWithdrawalTransfer(Long withdrawalId);

    /**
     * 定时任务：批量确认 PROCESSING 且到期的提现单（逐单隔离，返回处理条数）。
     *
     * @param limit 单批上限
     */
    int confirmProcessingWithdrawals(int limit);

    /**
     * 日终对账：近 N 天线上转账提现单与渠道结果比对，发现差异/长期受理中时告警管理员，
     * 并对可确认的 PROCESSING 单做自愈。返回发现差异的单数。
     */
    int reconcileWithdrawals(int days);

    /** 更新商家提现收款支付宝账号（登录账号或 2088 用户 ID；受变更冷却期限制） */
    void updateWithdrawAccount(Long merchantId, String account);
}
