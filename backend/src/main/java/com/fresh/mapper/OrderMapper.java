package com.fresh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fresh.dto.GroupPageRow;
import com.fresh.entity.Order;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface OrderMapper extends BaseMapper<Order> {

    /**
     * 我的订单「按组聚合分页」：一页选出的是一整笔账单（group_no），不是单张子单。
     *
     * <p>过滤（status / orderNo）与旧接口一致，但分页单位是组：组内取最早创建时间排序，
     * 再回查该组的全部子单——避免跨店合单的两张子单被拆到两页（旧前端会因此只显示半边账单）。
     * 单店铺订单的 group_no 已回填为自身订单号，走同一套逻辑。</p>
     */
    @Select("""
        SELECT COALESCE(group_no, order_no) AS groupNo,
               MIN(created_at) AS minCreatedAt,
               MAX(id) AS maxId
        FROM `order`
        WHERE user_id = #{userId}
          AND (#{status} IS NULL OR status = #{status})
          AND (#{orderNo} IS NULL OR order_no = #{orderNo})
        GROUP BY COALESCE(group_no, order_no)
        ORDER BY MIN(created_at) DESC, MAX(id) DESC
        LIMIT #{offset}, #{size}
        """)
    List<GroupPageRow> selectGroupPage(@Param("userId") Long userId,
                                       @Param("status") String status,
                                       @Param("orderNo") String orderNo,
                                       @Param("offset") long offset,
                                       @Param("size") long size);

    /** 与 {@link #selectGroupPage} 同口径的组总数（分页 total 为「账单数」而非「子单数」） */
    @Select("""
        SELECT COUNT(DISTINCT COALESCE(group_no, order_no))
        FROM `order`
        WHERE user_id = #{userId}
          AND (#{status} IS NULL OR status = #{status})
          AND (#{orderNo} IS NULL OR order_no = #{orderNo})
        """)
    long countGroupPage(@Param("userId") Long userId,
                        @Param("status") String status,
                        @Param("orderNo") String orderNo);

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
