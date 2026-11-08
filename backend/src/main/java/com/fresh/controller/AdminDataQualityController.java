package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.DataQualityEventHandleForm;
import com.fresh.dto.DataQualityEventStatsVO;
import com.fresh.dto.DataQualityEventVO;
import com.fresh.service.DataQualityEventScanService;
import com.fresh.service.DataQualityEventService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

/**
 * 平台管理端：数据质量事件中心（P1-D2）。
 *
 * <ul>
 *   <li>GET  /api/admin/data-quality/events：事件分页查询（domain/ruleCode/severity/status/keyword）；</li>
 *   <li>GET  /api/admin/data-quality/stats：按 domain 统计（总量 + 待处理量）；</li>
 *   <li>POST /api/admin/data-quality/events/{id}/handle：处理事件（HANDLE/IGNORE）；</li>
 *   <li>POST /api/admin/data-quality/scan：立即扫描 5 条规则来源（演示/验收复跑）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin/data-quality")
@RequireRole(value = "ADMIN", message = "仅平台管理员可访问数据质量事件中心")
public class AdminDataQualityController {

    @Autowired
    private DataQualityEventService dataQualityEventService;

    @Autowired
    private DataQualityEventScanService dataQualityEventScanService;

    @GetMapping("/events")
    public Result<Page<DataQualityEventVO>> events(
            @RequestParam(required = false) String domain,
            @RequestParam(required = false) String ruleCode,
            @RequestParam(required = false) String severity,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer days,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(dataQualityEventService.list(
                domain, ruleCode, severity, status, keyword, days, from, to, page, size));
    }

    @GetMapping("/stats")
    public Result<DataQualityEventStatsVO> stats() {
        return Result.success(dataQualityEventService.stats());
    }

    @PostMapping("/events/{id}/handle")
    public Result<String> handle(@PathVariable Long id,
                                 @RequestBody @Valid DataQualityEventHandleForm form) {
        String action = form.getAction().trim().toUpperCase();
        dataQualityEventService.handle(id, action, UserContext.getUserId());
        return Result.success("HANDLE".equals(action) ? "事件已标记为已处理" : "事件已忽略");
    }

    @PostMapping("/scan")
    public Result<Map<String, Integer>> scan() {
        return Result.success(dataQualityEventScanService.scanAll());
    }
}
