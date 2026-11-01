package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.StockAlertVO;

/**
 * 库存预警服务：低库存定时扫描 + 预警处理。
 */
public interface StockAlertService {

    /** 扫描低库存商品并生成预警（无待处理预警时才生成，避免重复） */
    void scanLowStock();

    /** 预警分页（含商品信息；平台管理员查全平台，商家仅查本店铺商品） */
    Page<StockAlertVO> page(Long userId, String role, String status, long page, long size);

    /** 处理预警（平台管理员可处理任意预警，商家仅限本店铺） */
    void handle(Long alertId, Long operatorUserId, String role);

    /**
     * 补货建议（生鲜「损耗率 vs 缺货率」均衡算法）：
     * 补货量以「采购周期 + 安全天数」为下界防缺货，以「剩余保质期内可售完量」为上界防损耗；
     * 两约束冲突时返回折扣清仓建议而非补货数量。
     */
    com.fresh.dto.RestockAdviceVO restockAdvice(Long userId, Long productId);

    /**
     * 智能补货建议列表（供应链「以销定采」联动）：对本店在售商品逐个计算补货建议，
     * 仅返回决策为 RESTOCK 的商品（按可售天数升序 = 越快断货越靠前），至多 10 条；
     * 每条附推荐供应商与建议采购单价，供「一键生成采购单」直接落地。
     */
    java.util.List<com.fresh.dto.RestockSuggestionVO> restockSuggestions(Long userId);

    /**
     * 按补货建议一键生成采购单（以销定采联动闭环）：
     * 数量缺省取建议补货量；supplierId 显式指定时校验本店归属与资质有效期，
     * 未指定时沿用该商品最近一张采购单的可用供应商；单价取商品成本价。
     * 生成 PENDING 采购单，走既有「入库」流程收货。
     */
    com.fresh.dto.PurchaseVO restockPurchase(Long userId, Long productId, Integer quantity, Long supplierId,
            java.math.BigDecimal unitPrice);

    /**
     * 本店供应商履约评分表（损耗反哺上游）：按采购退货量与「保质期已过但批次仍有剩余」的
     * 过期未售量算退货率/损耗率，加权成 0~100 分与 A/B/C/D 等级，超观察线标记需关注。
     * 评分驱动补货建议的供应商推荐排序（问题供应商降权而不是禁止，避免无供应商可选）。
     */
    java.util.List<com.fresh.algorithm.SupplierScore.Row> supplierScorecard(Long userId);
}
