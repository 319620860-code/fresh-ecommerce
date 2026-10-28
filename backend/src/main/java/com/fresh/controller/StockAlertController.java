package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.PurchaseVO;
import com.fresh.dto.RestockAdviceVO;
import com.fresh.dto.RestockSuggestionVO;
import com.fresh.dto.StockAlertVO;
import com.fresh.service.StockAlertService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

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

    /** 智能补货建议列表（以销定采联动）：仅返回建议补货的商品，附推荐供应商与采购单价 */
    @GetMapping("/restock-suggestions")
    public Result<List<RestockSuggestionVO>> restockSuggestions() {
        return Result.success(stockAlertService.restockSuggestions(UserContext.getUserId()));
    }

    /** 按补货建议一键生成采购单（以销定采联动闭环）：数量缺省取建议量，供应商/单价自动落地 */
    @PostMapping("/restock-purchase")
    public Result<PurchaseVO> restockPurchase(@RequestBody Map<String, Object> body) {
        Long productId = body.get("productId") == null ? null : Long.valueOf(String.valueOf(body.get("productId")));
        if (productId == null) {
            return Result.error("缺少 productId");
        }
        Integer quantity = body.get("quantity") == null ? null : Integer.valueOf(String.valueOf(body.get("quantity")));
        Long supplierId = body.get("supplierId") == null || String.valueOf(body.get("supplierId")).isBlank()
                ? null : Long.valueOf(String.valueOf(body.get("supplierId")));
        java.math.BigDecimal unitPrice = null;
        if (body.get("unitPrice") != null && !String.valueOf(body.get("unitPrice")).isBlank()) {
            try {
                unitPrice = new java.math.BigDecimal(String.valueOf(body.get("unitPrice")));
            } catch (NumberFormatException e) {
                return Result.error("unitPrice 格式错误");
            }
        }
        return Result.success(stockAlertService.restockPurchase(UserContext.getUserId(), productId, quantity, supplierId, unitPrice));
    }
}
