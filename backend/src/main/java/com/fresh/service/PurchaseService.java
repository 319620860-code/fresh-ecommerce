package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.PurchaseBatchForm;
import com.fresh.dto.PurchaseBatchVO;
import com.fresh.dto.PurchaseStatsVO;
import com.fresh.dto.PurchaseVO;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 采购入库服务（进销存「进」环节）。
 */
public interface PurchaseService {

    /** 创建采购单（PENDING）。supplierId 可为 null（自由文本 supplier 兜底）；batchNo/producedAt/expiresAt 为批次效期信息（D3 品质可视化数据源） */
    PurchaseVO create(Long userId, Long productId, Integer quantity, Long supplierId, String supplier,
                      BigDecimal unitPrice, String batchNo, LocalDateTime producedAt,
                      LocalDateTime expiresAt, String remark);

    /** 本店采购单分页 */
    Page<PurchaseVO> pageByUser(Long userId, String status, long page, long size);

    /** 待入库采购单改供应商/单价：仅 PENDING；供应商须属本店且资质未过期，单价 > 0 */
    PurchaseVO updatePending(Long userId, Long purchaseId, Long supplierId, BigDecimal unitPrice);

    /** 入库：库存 += quantity，采购单置 STOCKED，并自动解除该商品的待处理库存预警 */
    PurchaseVO receive(Long userId, Long purchaseId);

    /** 作废：仅 PENDING 可转 CANCELLED（CAS 防并发重复提交） */
    PurchaseVO cancel(Long userId, Long purchaseId);

    /**
     * 采购退货：已入库单按量退货，库存 -= quantity（原子扣减，库存不足拒绝），
     * 记反向 PURCHASE_RETURN 流水；累计退货量不得超过原采购量。
     */
    PurchaseVO returnPurchase(Long userId, Long purchaseId, Integer quantity, String reason);

    /** 采购统计：金额汇总 / 各状态单数 / 供应商供货排行 / 近 30 天趋势 */
    PurchaseStatsVO stats(Long userId);

    /** 批次级视图（已入库采购单即批次，含剩余量与到期天数），支持 FIFO 与临期精度 */
    List<PurchaseBatchVO> batches(Long userId, Long productId);

    /**
     * 批量建单：一次提交多行明细（≤20 行），供应商/备注批内共享；
     * 每行一条采购单记录，单号 = 批次单号-行序号（前缀相同可归组）。
     */
    List<PurchaseVO> batchCreate(Long userId, PurchaseBatchForm form);

    /**
     * P0-1 产地直发：订单支付链路自动下发采购单（现采现发，跳过平台库存）。
     * 供应商沿用该商品最近一张有效采购单；过期/缺失落「待补选」，绝不静默挂无效供应商。
     * 由下单事务调用（merchantId 为商品归属商家，非下单用户），幂等靠调用方唯一 orderNo 语义。
     */
    PurchaseVO dispatch(Long merchantId, Long productId, Integer quantity, String orderNo);
}
