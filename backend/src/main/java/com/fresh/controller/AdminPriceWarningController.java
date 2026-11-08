package com.fresh.controller;

import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.service.ProductPriceAuditService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 平台管理端：价格告警汇总（价格记录页角标）。
 *
 * <p>数据来自真实改价审计日志，用商品当前成本价回算 {@code PriceGuardRules}，
 * 返回形状与 Mock 的 {@code /api/admin/price-logs/warnings} 一致：
 * {@code {total, byCode:[{code,count}]}}。</p>
 */
@RestController
@RequestMapping("/api/admin/price-logs")
@RequireRole(value = "ADMIN", message = "仅平台管理员可查看价格告警")
public class AdminPriceWarningController {

    @Autowired
    private ProductPriceAuditService productPriceAuditService;

    @GetMapping("/warnings")
    public Result<Map<String, Object>> warnings() {
        return Result.success(productPriceAuditService.warnings());
    }
}
