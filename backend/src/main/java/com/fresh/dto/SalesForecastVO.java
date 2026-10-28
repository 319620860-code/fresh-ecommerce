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

    /** 滚动原点回测的逐日准确率曲线；历史不足时为 null，前端据此隐藏该区块 */
    private Backtest backtest;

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

    /**
     * 滚动原点回测结果：同一目标日被多个原点、多个步长重复预测后的逐日准确率。
     * 与 {@link Metrics#getMape()}（单原点一次性留出）互为对照，见 {@code ForecastBacktest}。
     */
    @Data
    public static class Backtest {
        /** 被回测的模型（即最终采用模型） */
        private String model;
        /** 回测目标日（MM-dd） */
        private List<String> dates;
        /** 逐日 MAPE（%）；该日实际销量为 0 时为 null（MAPE 无定义，图表断开） */
        private List<Double> mape;
        /** 逐日 MAPE 的 7 日滚动平均，用于在噪声上看清趋势 */
        private List<Double> mapeMovingAverage;
        /** 全部「原点 × 步长」样本的 MAPE（%） */
        private double avgMape;
        /** 单原点一次性留出的 MAPE（%），便于对比两种口径差多少 */
        private double holdoutMape;
        /** 参与回测的目标日数 */
        private int days;
        /** 单个目标日最多被多少个预测原点命中 */
        private int origins;
        /** 参与统计的样本数（实际值 > 0 才计入） */
        private int samples;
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
