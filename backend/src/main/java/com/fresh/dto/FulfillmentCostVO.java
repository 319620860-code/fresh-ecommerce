package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 单均履约成本核算视图（即时零售时效体验闭环 4c）。
 *
 * <p>口径（论文 4.4 履约成本模型，成本项为经营常数、赔付项取真实发生额）：</p>
 * <ul>
 *   <li><b>配送成本</b>：干线 + 末端骑手基础成本 ¥4.00/单；</li>
 *   <li><b>冷链成本</b>：订单任一行商品冷链（coldChainRequired=1）时 +¥3.00/单温控附加；</li>
 *   <li><b>包装成本</b>：保温箱 + 冰袋 ¥1.50/单；</li>
 *   <li><b>赔付成本</b>：SLA「超时必赔」实际退回的配送费（payment 表 COMP 补偿单真实发生额）。</li>
 * </ul>
 * <p>单均履约成本 =（配送 + 冷链 + 包装 + 赔付）/ 履约单数；同时给出成本占 GMV 比例与近 7 天趋势。</p>
 */
@Data
public class FulfillmentCostVO {

    /** 统计窗口（天） */
    private Integer windowDays = 30;

    /** 窗口内履约单数（已支付及之后状态） */
    private Long orderCount;

    /** 窗口内 GMV（实付金额合计） */
    private BigDecimal gmv;

    /** 配送成本合计 */
    private BigDecimal deliveryCost;

    /** 冷链成本合计 */
    private BigDecimal coldChainCost;

    /** 包装成本合计 */
    private BigDecimal packagingCost;

    /** SLA 超时赔付合计（真实发生额） */
    private BigDecimal compensationCost;

    /** 履约总成本 */
    private BigDecimal totalCost;

    /** 单均履约成本 */
    private BigDecimal avgCost;

    /** 成本占 GMV 比例（%，保留 1 位小数） */
    private BigDecimal costRatio;

    /** 冷链单数（构成说明用） */
    private Long coldChainOrders;

    /** 赔付单数（构成说明用） */
    private Long compensationOrders;

    /** 近 7 天趋势 */
    private List<DailyCost> trend;

    @Data
    public static class DailyCost {
        private String date;
        private Long orderCount;
        private BigDecimal totalCost;
        private BigDecimal avgCost;
    }
}
