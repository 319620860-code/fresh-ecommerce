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
}
