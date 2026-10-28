package com.fresh.dto;

import lombok.Data;

import java.util.List;

/**
 * 平台运营数据分析（聚合 6 项多表关联统计结果，一次请求返回）。
 */
@Data
public class PlatformAnalyticsVO {

    /** 商品销量排行 TOP10（五表关联） */
    private List<ProductSalesRankVO> productRank;

    /** 分类销售占比（四表关联） */
    private List<CategorySalesVO> categorySales;

    /** 商家经营排行（LEFT JOIN + 子查询） */
    private List<MerchantRankVO> merchantRank;

    /** 用户消费排行 TOP10（user ⋈ order） */
    private List<UserConsumeRankVO> userRank;

    /** 近 7 日销售趋势（按日聚合，无订单日补零） */
    private List<DailySalesTrendVO> dailyTrend;

    /** 商品评价统计 TOP10（LEFT JOIN + CASE WHEN） */
    private List<ProductReviewStatVO> reviewStat;

    /** 转化率漏斗（P1-3 访问→加购→下单，含样本量披露） */
    private ConversionFunnelVO conversionFunnel;
}
