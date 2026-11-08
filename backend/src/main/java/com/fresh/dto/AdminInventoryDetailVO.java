package com.fresh.dto;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.Data;

import java.util.List;

/**
 * 平台管理端：库存总览详情（商品聚合 + 批次明细 + 流水）。
 */
@Data
public class AdminInventoryDetailVO {

    private AdminInventoryRowVO product;

    private List<AdminBatchVO> batches;

    /** 库存流水（created_at desc 分页） */
    private Page<AdminStockLogVO> logs;
}
