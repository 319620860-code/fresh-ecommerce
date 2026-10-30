package com.fresh.service;

import com.fresh.dto.MemberInfoVO;
import com.fresh.entity.Order;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 会员与积分服务。
 */
public interface MemberService {

    /** 会员中心信息：等级 / 折扣率 / 积分 / 成长值 / 升级进度 */
    MemberInfoVO getMemberInfo(Long userId);

    /** 积分流水（按时间倒序分页）：changeType EARN/SPEND/REFUND/EXPIRE */
    Map<String, Object> pointsLedger(Long userId, int page, int size);

    /** 每日签到状态：今天是否已签、当前连签天数、我的积分 */
    Map<String, Object> checkinStatus(Long userId);

    /** 每日签到（+5 积分，按天幂等）：返回本次奖励、连签天数与最新积分 */
    Map<String, Object> checkin(Long userId);

    /** 电子会员卡：会员号（Luhn 校验位）+ 条码数字 + 等级权益 + 会籍有效期 */
    Map<String, Object> memberCard(Long userId);

    /**
     * 复购率对比（复购留存抓手 6c）：会员 vs 普通用户的人均月均复购次数。
     * 口径：窗口内「人均复购 =（订单数 − 1）/ 人数 / 月数」，会员 = member_level_id &gt; 1。
     *
     * @param windowDays 统计窗口天数（建议 90）
     */
    com.fresh.dto.RepurchaseCompareVO repurchaseCompare(int windowDays);

    /** 获取会员折扣率（普通会员为 1.00） */
    BigDecimal getDiscountRate(Long userId);

    /** 支付成功后发放积分 + 成长值（幂等：同一订单仅发一次） */
    void grantOrderPoints(Order order);

    /** 下单时扣减积分（SPEND，幂等依赖调用方保证单次） */
    void spendPoints(Long userId, int points, String orderNo);

    /**
     * 退还订单抵扣积分（REFUND 流水）。
     * 增量语义：以该订单累计已退积分为基线只补差额——部分退款后再退剩余，
     * 累计恰好等于全额退一次；基线已足时幂等返回（重复执行不重复加回）。
     */
    void refundPoints(Long userId, int points, String orderNo);

    /**
     * 同上，额外指定 bizNo 后缀（传退款单号）以区分同一订单的多次退款流水。
     * 首次退还（无历史流水）仍用无后缀的 {@code REFUND:orderNo}。
     */
    void refundPoints(Long userId, int points, String orderNo, String idemSuffix);

    /**
     * 退款时扣回该单支付赠送的积分（DEDUCT 流水）。
     * 增量语义：扣回量 = 原发放量 - 该单已扣回量（含历次部分退款按比例扣回），
     * 以「累计不超过原发放量」为上限闸门；已扣足时幂等返回。
     * 成长值不扣回（等级不清零，常见电商做法）；余额不足时按 0 兜底，不产生负积分。
     */
    void revokeEarnedPoints(Long userId, String orderNo);

    /**
     * 部分退款时按比例扣回赠送积分（P3-1）：扣回量 = 原发放 × (退款额 / 实付额)，向下取整。
     * 幂等键为「订单号 + 退款单号」，同一订单多次部分退款各扣各的。
     */
    void revokeEarnedPointsPartial(Long userId, String orderNo,
                                   java.math.BigDecimal ratio, String refundNo);
}
