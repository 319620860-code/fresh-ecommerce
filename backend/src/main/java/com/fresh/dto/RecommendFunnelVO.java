package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 推荐归因漏斗（管理端「推荐效果」页签）：曝光→点击→成交三段，含按推荐位拆分。
 * 字段与 Node 演示端 {@code /api/admin/stats/recommend-funnel} 完全对齐，前端同一份模板可用。
 */
@Data
public class RecommendFunnelVO {

    /** 统计窗口（天） */
    private int days;

    /** 推荐位曝光次数 */
    private long exposures;

    /** 推荐位点击次数 */
    private long clicks;

    /** 点击率（%，点击 / 曝光） */
    private double ctr;

    /** 归因到推荐位的成交订单数 */
    private long convertedOrders;

    /** 点击转化率（%，成交订单 / 点击） */
    private double conversionRate;

    /** 推荐归因 GMV（元） */
    private BigDecimal recommendGmv;

    /** 同窗口平台已支付 GMV（元），作为占比分母 */
    private BigDecimal totalGmv;

    /** 推荐 GMV 占比（%） */
    private double gmvShare;

    /** 按推荐位拆分 */
    private List<Source> sources;

    /** 口径说明 */
    private String note;

    /** 单个推荐位（rec:home / rec:detail / rec:cart / rec:repurchase） */
    @Data
    public static class Source {
        private String source;
        private long exposures;
        private long clicks;
        private long orders;
        private BigDecimal gmv;
        private double ctr;
    }
}
