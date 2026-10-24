package com.fresh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fresh.entity.PurchaseOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface PurchaseOrderMapper extends BaseMapper<PurchaseOrder> {

    /** 商家采购金额/单数汇总（已入库/待入库/已作废） */
    @Select("""
        SELECT
          COALESCE(SUM(CASE WHEN status='STOCKED'   THEN COALESCE(unit_price,0)*quantity ELSE 0 END),0) AS totalAmount,
          COALESCE(SUM(CASE WHEN status='PENDING'   THEN COALESCE(unit_price,0)*quantity ELSE 0 END),0) AS pendingAmount,
          COALESCE(SUM(CASE WHEN status='CANCELLED' THEN COALESCE(unit_price,0)*quantity ELSE 0 END),0) AS cancelledAmount,
          COUNT(CASE WHEN status='STOCKED'   THEN 1 END) AS stockedCount,
          COUNT(CASE WHEN status='PENDING'   THEN 1 END) AS pendingCount,
          COUNT(CASE WHEN status='CANCELLED' THEN 1 END) AS cancelledCount
        FROM purchase_order WHERE merchant_id = #{merchantId}
        """)
    Map<String, Object> summaryByMerchant(@Param("merchantId") Long merchantId);

    /** 供应商供货排行（按采购金额，排除已作废） */
    @Select("""
        SELECT COALESCE(supplier,'未指定') AS supplierName, supplier_id AS supplierId,
               COALESCE(SUM(COALESCE(unit_price,0)*quantity),0) AS amount,
               COUNT(*) AS cnt
        FROM purchase_order
        WHERE merchant_id = #{merchantId} AND status <> 'CANCELLED'
        GROUP BY supplier, supplier_id
        ORDER BY amount DESC LIMIT 5
        """)
    List<Map<String, Object>> supplierRank(@Param("merchantId") Long merchantId);

    /** 近 30 天每日采购金额趋势 */
    @Select("""
        SELECT DATE(created_at) AS day,
               COALESCE(SUM(COALESCE(unit_price,0)*quantity),0) AS amount
        FROM purchase_order
        WHERE merchant_id = #{merchantId}
          AND created_at >= DATE_SUB(CURDATE(), INTERVAL 30 DAY)
        GROUP BY DATE(created_at) ORDER BY day ASC
        """)
    List<Map<String, Object>> dailyTrend(@Param("merchantId") Long merchantId);
}
