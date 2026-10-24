package com.fresh.dto;

import lombok.Data;

import java.util.List;

/**
 * 销量预测结果（供 ECharts 历史/预测双曲线 + 补货建议表使用）。
 */
@Data
public class SalesForecastVO {

    /** 预测天数（horizon） */
    private int horizonDays;

    /** 历史日期（MM-dd） */
    private List<String> historyDates;
    /** 历史日销量（件） */
    private List<Integer> historyValues;

    /** 预测日期（MM-dd） */
    private List<String> forecastDates;
    /** 预测日销量 */
    private List<Double> forecastValues;
    /** 置信区间下界 */
    private List<Double> lowerBounds;
    /** 置信区间上界 */
    private List<Double> upperBounds;

    /** 外生因子逐日乘性系数（节假日/节令 × 天气），用于解释预测为何偏高/偏低（论文 4.1） */
    private List<Double> adjustFactors;
    /** 外生因子逐日备注（如「国庆」「春节」「天气1.25」），供前端图表 tooltip 展示 */
    private List<String> adjustNotes;
    /** 天气因子是否启用（false 表示仅节假日/节令因子生效） */
    private boolean weatherEnabled;

    /** 模型评估指标 */
    private Metrics metrics;

    /** 补货建议（按紧急度排序） */
    private List<ReplenishItem> replenishment;

    @Data
    public static class Metrics {
        /** 最终采用的模型名 */
        private String model;
        /** 平均绝对误差 */
        private double mae;
        /** 平均绝对百分比误差（%） */
        private double mape;
        /** 均方根误差 */
        private double rmse;
        /** 历史日均销量 */
        private double avgDaily;
        /** 参与训练的历史天数 */
        private int historyDays;
        /** 各候选模型评分（体现"模型择优"） */
        private List<ModelScore> candidates;
    }

    @Data
    public static class ModelScore {
        private String model;
        private double mae;
        private double mape;
        private double rmse;
    }

    @Data
    public static class ReplenishItem {
        private Long productId;
        private String productName;
        private String productImage;
        private Integer stock;
        private Integer alertThreshold;
        /** 近 14 天日均销量 */
        private double avgDaily;
        /** 未来 horizon 天预测需求 */
        private double forecastTotal;
        /** 建议补货量（含安全库存） */
        private int suggestReplenish;
        /** 预计可售天数 */
        private double daysToStockout;
        /** 紧急度：HIGH / MEDIUM / LOW */
        private String urgency;
    }
}
