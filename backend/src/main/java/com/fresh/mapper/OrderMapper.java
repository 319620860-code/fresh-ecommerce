package com.fresh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fresh.entity.Order;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface OrderMapper extends BaseMapper<Order> {

    /**
     * 站外投放渠道读数：按渠道短码分组的「有效订单数 + GMV」。
     *
     * <p>口径与平台侧统计一致：只纳入已支付及以上（PAID/SHIPPED/DELIVERED/COMPLETED），
     * 金额取 {@code pay_amount}（实付）不是 {@code total_amount}；
     * {@code traffic_source} 为空（自然流量、历史单、演示种子单）统一归 {@code (direct)} 桶，
     * 免得读数里出现"看不见的单"。镜像侧 {@code /api/merchant/traffic-sources} 同口径。</p>
     */
    @Select("""
        SELECT COALESCE(traffic_source, '(direct)') AS trafficSource,
               COUNT(DISTINCT id) AS orderCount,
               IFNULL(SUM(pay_amount), 0) AS payAmount
        FROM `order`
        WHERE merchant_id = #{merchantId}
          AND status IN ('PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED')
          AND created_at >= DATE_SUB(CURDATE(), INTERVAL #{days} DAY)
        GROUP BY COALESCE(traffic_source, '(direct)')
        ORDER BY payAmount DESC
        """)
    List<Map<String, Object>> trafficSourceRank(@Param("merchantId") Long merchantId, @Param("days") int days);
}
