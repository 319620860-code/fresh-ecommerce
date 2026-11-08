package com.fresh.dto;

import lombok.Data;

/**
 * 履约 SLA 概览（近 30 天）。
 */
@Data
public class SlaOverviewVO {

    /** 统计窗口（天） */
    private int windowDays;

    /** 纳入统计的订单数（有预计送达时间） */
    private int totalOrders;

    /** 按时送达订单数 */
    private int onTimeOrders;

    /** 迟到送达订单数 */
    private int lateOrders;

    /** 按时率（%，0-100）；无已送达样本时为 null，前端显示「—」 */
    private Double onTimeRate;

    /** 在途超时订单数（未送达且已超预计到达时间） */
    private int atRiskOrders;

    /** 冷链订单数 */
    private int coldChainOrders;

    /** 冷链订单按时率（%）；无冷链已送达样本时为 null，前端显示「—」 */
    private Double coldChainOnTimeRate;

    /** 迟到订单平均延迟分钟数 */
    private long avgDelayMinutes;

    // ---------- 半小时达专项（deliveryMode=HALF_HOUR） ----------

    /** 纳入统计的半小时达订单数（有预计送达时间） */
    private int halfHourOrders;

    /** 半小时达订单中按时送达的订单数 */
    private int halfHourOnTimeOrders;

    /** 半小时达订单按时率（%）；无已送达样本时为 null，前端显示「—」 */
    private Double halfHourOnTimeRate;
}
