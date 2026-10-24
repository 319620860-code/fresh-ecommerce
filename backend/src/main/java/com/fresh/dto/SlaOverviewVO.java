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

    /** 按时率（%，0-100） */
    private double onTimeRate;

    /** 在途超时订单数（未送达且已超预计到达时间） */
    private int atRiskOrders;

    /** 冷链订单数 */
    private int coldChainOrders;

    /** 冷链订单按时率（%） */
    private double coldChainOnTimeRate;

    /** 迟到订单平均延迟分钟数 */
    private long avgDelayMinutes;
}
