package com.fresh.mapper;

import com.fresh.dto.CategorySalesVO;
import com.fresh.dto.DailySalesTrendVO;
import com.fresh.dto.MerchantRankVO;
import com.fresh.dto.ProductReviewStatVO;
import com.fresh.dto.ProductSalesRankVO;
import com.fresh.dto.UserConsumeRankVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 平台运营统计 Mapper（多表关联查询）。
 *
 * <p>与项目其余部分（MyBatis-Plus 单表 + 内存组装）不同，本 Mapper 的 SQL 全部手写在
 * {@code resources/mapper/StatsMapper.xml} 中，用于平台管理端的数据分析，
 * 覆盖多表 INNER JOIN / LEFT JOIN、GROUP BY 聚合、CASE WHEN、子查询、HAVING 等 SQL 能力。</p>
 *
 * <p>统计口径：仅纳入「已支付及以上」状态订单（PAID/SHIPPED/DELIVERED/COMPLETED），
 * 待支付与已取消订单不计入销售额。</p>
 */
@Mapper
public interface StatsMapper {

    /** 商品销量排行 TOP N：order_item ⋈ order ⋈ product ⋈ category ⋈ merchant */
    List<ProductSalesRankVO> productSalesRank(@Param("limit") int limit);

    /** 分类销售占比：order_item ⋈ order ⋈ product ⋈ category */
    List<CategorySalesVO> categorySales();

    /** 商家经营排行：merchant LEFT JOIN order LEFT JOIN order_item（含商品数子查询） */
    List<MerchantRankVO> merchantRank();

    /** 用户消费排行 TOP N：user ⋈ order */
    List<UserConsumeRankVO> userConsumeRank(@Param("limit") int limit);

    /** 平台近 N 日销售趋势：order 按日分组聚合 */
    List<DailySalesTrendVO> dailyTrend(@Param("days") int days);

    /** 商品评价统计 TOP N：product LEFT JOIN review（CASE WHEN 统计好评） */
    List<ProductReviewStatVO> productReviewStat(@Param("limit") int limit);

    /**
     * 商家商品损耗统计：product LEFT JOIN stock_log
     * （CASE WHEN 分别聚合损耗量/入库量 + NULLIF 防除零算损耗率）
     */
    List<com.fresh.dto.ProductLossVO> productLossByMerchant(@Param("merchantId") Long merchantId);

    /**
     * 转化率漏斗原始计数（P1-3）：user_behavior 按 VIEW/CART/ORDER 去重人数。
     * 比率由服务层计算（含样本量口径披露），SQL 只出原始分母。
     */
    com.fresh.dto.ConversionFunnelVO conversionFunnel(@Param("days") int days);
}
