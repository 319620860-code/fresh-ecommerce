package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.AdminInventoryDetailVO;
import com.fresh.dto.AdminInventoryRowVO;

/**
 * 平台管理端：库存总览（跨商家，仅去掉商家归属限制）。
 */
public interface AdminInventoryService {

    /**
     * 商品级库存聚合分页。
     *
     * @param keyword    商品名模糊匹配
     * @param merchantId 商家过滤
     * @param lowOnly    true 时只看缺货/低库存（库存 <= 预警阈值）
     */
    Page<AdminInventoryRowVO> page(String keyword, Long merchantId, Boolean lowOnly, long page, long size);

    /**
     * 商品库存详情：批次明细（全状态）+ 库存流水（created_at 倒序分页）。
     */
    AdminInventoryDetailVO detail(Long productId, int logPage, int logSize);
}
