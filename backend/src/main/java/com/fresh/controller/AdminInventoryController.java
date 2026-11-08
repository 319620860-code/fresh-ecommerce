package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.dto.AdminInventoryDetailVO;
import com.fresh.dto.AdminInventoryRowVO;
import com.fresh.service.AdminInventoryService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台管理端：库存总览。
 *
 * <ul>
 *   <li>GET /api/admin/inventory：商品级库存聚合（库存量、可售批次合计、D-3 临期批次数、缺货/低库存）；</li>
 *   <li>GET /api/admin/inventory/{productId}：批次明细 + 库存流水（倒序分页）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin/inventory")
@RequireRole(value = "ADMIN", message = "仅平台管理员可查看全平台库存")
public class AdminInventoryController {

    @Autowired
    private AdminInventoryService adminInventoryService;

    @GetMapping
    public Result<Page<AdminInventoryRowVO>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) Boolean lowOnly,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(adminInventoryService.page(keyword, merchantId, lowOnly, page, size));
    }

    @GetMapping("/{productId}")
    public Result<AdminInventoryDetailVO> detail(
            @PathVariable Long productId,
            @RequestParam(defaultValue = "1") int logPage,
            @RequestParam(defaultValue = "10") int logSize) {
        return Result.success(adminInventoryService.detail(productId, logPage, logSize));
    }
}
