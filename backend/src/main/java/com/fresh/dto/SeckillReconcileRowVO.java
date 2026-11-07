package com.fresh.dto;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 秒杀库存对账日报的一行（P2）。
 *
 * <p>口径：</p>
 * <ul>
 *   <li>{@code initialStock}：投放初始库存（对账基线）；</li>
 *   <li>{@code soldCount}：{@code seckill_order} 成功条数（每次抢购 1 件）；</li>
 *   <li>{@code stockOutQty}：{@code stock_log} 中这批秒杀订单的净出库量（预占 - 取消/退款回补）；</li>
 *   <li>{@code remainingStock}：{@code seckill_activity.seckill_stock} 当前剩余；</li>
 *   <li>{@code quotaDiff}：额度账差 = 剩余 -（投放 - 成交），手工改库存会在这里暴露；</li>
 *   <li>{@code ledgerDiff}：流水账差 = 成交 - 流水出库，秒杀成单与商品库存流水不一致时暴露；</li>
 *   <li>{@code diff}：两账差中绝对值较大的一个（带符号）；</li>
 *   <li>{@code grade}：OK / WARN / BLOCK，按差异阈值分级。</li>
 * </ul>
 */
@Data
public class SeckillReconcileRowVO {

    /** 对应 data_quality_event.id（实时预览行为空） */
    private Long eventId;

    /** 事件归属日（实时预览行为今天） */
    private LocalDate eventDay;

    /** 事件首次产生时间 */
    private LocalDateTime createdAt;

    /** 事件处理状态：OPEN/HANDLED/IGNORED（实时预览行为空） */
    private String status;

    /** 事件严重级别：INFO/WARN/BLOCK（实时预览行已按分级给值） */
    private String severity;

    /** 对账分级：OK/WARN/BLOCK（INFO 事件对外显示为 OK） */
    private String grade;

    private Long activityId;

    private String title;

    private Integer initialStock;

    private Integer soldCount;

    private Integer stockOutQty;

    private Integer remainingStock;

    private Integer expectedRemaining;

    private Integer quotaDiff;

    private Integer ledgerDiff;

    private Integer diff;

    /** 可读详情（同时作为事件 detail 落库） */
    private String detail;
}
