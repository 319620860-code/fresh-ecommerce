package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.RestockAdviceVO;
import com.fresh.dto.StockAlertVO;
import com.fresh.service.StockAlertService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/**
 * 库存预警接口（商家/平台管理员可见可处理，由 @RequireRole 统一校验角色）。
 */
@RestController
@RequestMapping("/api/stock-alerts")
@RequireRole(value = {"MERCHANT", "ADMIN"}, message = "仅商家或平台管理员可查看库存预警")
public class StockAlertController {

    @Autowired
    private StockAlertService stockAlertService;

    /** 预警列表 */
    @GetMapping
    public Result<Page<StockAlertVO>> page(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(stockAlertService.page(UserContext.getUserId(), UserContext.getRole(), status, page, size));
    }

    /** 处理预警 */
    @PostMapping("/{id}/handle")
    public Result<Void> handle(@PathVariable Long id) {
        stockAlertService.handle(id, UserContext.getUserId(), UserContext.getRole());
        return Result.success();
    }

    /** 补货建议（双约束均衡：防缺货 vs 防损耗；两约束冲突时返回折扣清仓建议） */
    @GetMapping("/restock-advice")
    public Result<RestockAdviceVO> restockAdvice(@RequestParam Long productId) {
        return Result.success(stockAlertService.restockAdvice(UserContext.getUserId(), productId));
    }
}
