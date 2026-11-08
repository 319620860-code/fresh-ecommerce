package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.entity.OpsAuditLog;
import com.fresh.service.OpsAuditService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台操作审计查询（仅平台管理员）。
 * 与隐私审计一致：日志本身也属于敏感数据，普通角色不可读。
 */
@RestController
@RequestMapping("/api/admin/ops-audit-logs")
@RequireRole(value = "ADMIN", message = "仅平台管理员可查看操作审计")
public class AdminOpsAuditController {

    @Autowired
    private OpsAuditService opsAuditService;

    @GetMapping
    public Result<Page<OpsAuditLog>> page(@RequestParam(defaultValue = "1") long page,
                                          @RequestParam(defaultValue = "20") long size,
                                          @RequestParam(required = false) String scene) {
        return Result.success(opsAuditService.page(page, size, scene));
    }
}
