package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 智能活动推荐结果（秒杀/预售自动计算链路输出结构）。
 *
 * <p>整条链路的数据输入、计算规则与输出结构见 {@code ActivityRecommendationServiceImpl} 类级文档。
 * 本 VO 仅承载输出：引擎参数、秒杀推荐、预售推荐、跳过清单（含跳过原因）。</p>
 */
@Data
public class ActivityRecommendationVO {

    /** 生成时间 */
    private LocalDateTime generatedAt;

    /** 引擎参数（可解释：把"算的是啥"暴露给前端展示） */
    private EngineConfig config;

    /** 秒杀推荐清单 */
    private List<SeckillRec> seckill;

    /** 预售推荐清单 */
    private List<PresaleRec> presale;

    /** 惜食盲盒推荐清单（临期 / 积压慢销商品自动成组，对齐演示端 blindBox） */
    private List<BlindBoxRec> blindBox;

    /** 节气推荐清单（当前节气匹配当季时令商品，对齐演示端 solarTerm） */
    private List<SolarTermRec> solarTerm;

    /** 未入选商品（库存紧俏等，维持原价）及原因 */
    private List<SkipItem> skipped;

    @Data
    public static class EngineConfig {
        /** 秒杀窗口（小时） */
        private int seckillWindowHours;
        /** 预售窗口（天） */
        private int presaleWindowDays;
        /** 预售发货前置天数（预售结束后再 +N 天发货） */
        private int presaleDeliveryLeadDays;
        /** 折扣率下限（最多几折） */
        private BigDecimal minRate;
        /** 建议库存安全系数（预测需求 × 系数） */
        private double stockSafetyFactor;
        /** 数据基准日（销量历史截至日） */
        private String dataAsOf;
        /** 采用的门店级销量预测模型（复用 SalesForecastService，best-effort） */
        private String forecastModel;
    }

    /** 秒杀推荐项 */
    @Data
    public static class SeckillRec {
        private Long productId;
        private String productName;
        private String productImage;
        private Long categoryId;
        private String freshnessLevel;
        /** 系统建议标题 */
        private String suggestTitle;
        /** 建议秒杀价 */
        private BigDecimal suggestSeckillPrice;
        /** 建议折扣率（建议价 / 原价） */
        private BigDecimal suggestRate;
        /** 建议秒杀库存 */
        private Integer suggestStock;
        /** 建议每人限购 */
        private Integer limitPerUser;
        private LocalDateTime startTime;
        private LocalDateTime endTime;
        /** 计算依据的输入数据快照 */
        private Inputs inputs;
        /** 推荐理由（中文，逐条） */
        private List<String> reasons;
        /** 紧急度：HIGH / MEDIUM / LOW */
        private String urgency;
        /** 推荐强度评分 0~100（用于排序） */
        private Integer score;
    }

    /** 预售推荐项（在秒杀项基础上多了发货时间） */
    @Data
    public static class PresaleRec {
        private Long productId;
        private String productName;
        private String productImage;
        private Long categoryId;
        private String freshnessLevel;
        private String suggestTitle;
        private BigDecimal suggestPresalePrice;
        private BigDecimal suggestRate;
        private Integer suggestStock;
        private Integer limitPerUser;
        private LocalDateTime startTime;
        private LocalDateTime endTime;
        private LocalDateTime deliveryTime;
        private Inputs inputs;
        private List<String> reasons;
        private String urgency;
        private Integer score;
    }

    /** 盲盒内单品 */
    @Data
    public static class BlindBoxItem {
        private Long productId;
        private String productName;
        private String productImage;
        private BigDecimal price;
        private Integer quantity;
    }

    /** 惜食盲盒推荐项（字段与演示端 blindBox 项一一对应） */
    @Data
    public static class BlindBoxRec {
        private String key;
        private String suggestTitle;
        private List<BlindBoxItem> items;
        /** 盒内件数合计 */
        private Integer itemCount;
        /** 原价合计 */
        private BigDecimal originalTotal;
        private BigDecimal suggestPrice;
        /** 建议价相对原价的折扣百分比 */
        private Integer savePercent;
        private Integer suggestStock;
        private String coverImage;
        private List<String> reasons;
        private String urgency;
        private Integer score;
    }

    /** 节气推荐命中的当季商品 */
    @Data
    public static class SolarTermProduct {
        private Long productId;
        private String productName;
        private String productImage;
        private BigDecimal price;
    }

    /** 节气推荐项（字段与演示端 solarTerm 项一一对应） */
    @Data
    public static class SolarTermRec {
        private String termName;
        private String nextName;
        private String season;
        private String seasonLabel;
        private String theme;
        private String tip;
        private String suggestTitle;
        private List<SolarTermProduct> matchedProducts;
        private Integer matchedCount;
        private List<String> reasons;
        private String urgency;
        private Integer score;
    }

    /** 计算依据的输入数据快照（让推荐"可解释"） */
    @Data
    public static class Inputs {
        /** 当前库存 */
        private Integer stock;
        /** 库存预警阈值 */
        private Integer alertThreshold;
        /** 近 14 天日均销量 */
        private Double avgDaily;
        /** 预计可售天数 = stock / avgDaily */
        private Double daysToStockout;
        /** 距到期天数 */
        private Long daysToExpiry;
        /** 活动窗口内预测需求（avgDaily × 窗口时长） */
        private Integer forecastDemand;
        /** 当前售价 */
        private BigDecimal price;
    }

    /** 跳过项 */
    @Data
    public static class SkipItem {
        private Long productId;
        private String productName;
        private String reason;
    }
}
