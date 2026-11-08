package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.PrivacyAuditLogVO;
import com.fresh.dto.PrivacyUnmaskForm;
import com.fresh.service.PrivacyAuditService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 平台管理端：隐私明文查看与审计。
 *
 * <ul>
 *   <li>POST /unmask：查看风控主体 / 订单收货信息明文，必须填写原因并留痕；</li>
 *   <li>GET  /audit-logs：明文查看审计分页（时间倒序）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin/privacy")
@RequireRole(value = "ADMIN", message = "仅平台管理员可查看隐私明文")
public class AdminPrivacyController {

    @Autowired
    private PrivacyAuditService privacyAuditService;

    @PostMapping("/unmask")
    public Result<Map<String, Object>> unmask(@RequestBody(required = false) PrivacyUnmaskForm form) {
        if (form == null) {
            return Result.error("请提交要查看的记录");
        }
        return Result.success(privacyAuditService.unmask(
                form.getScene(), form.getId(), form.getReason(), UserContext.getUserId()));
    }

    @GetMapping("/audit-logs")
    public Result<Page<PrivacyAuditLogVO>> auditLogs(@RequestParam(defaultValue = "1") long page,
                                                     @RequestParam(defaultValue = "20") long size) {
        return Result.success(privacyAuditService.page(page, size));
    }
}
