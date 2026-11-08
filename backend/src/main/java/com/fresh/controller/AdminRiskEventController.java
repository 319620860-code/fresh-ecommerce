package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.RiskEventReviewForm;
import com.fresh.dto.RiskEventStatsVO;
import com.fresh.entity.RiskEvent;
import com.fresh.service.RiskEventService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台管理端：风控事件查询与统计（P1-D3）。
 *
 * <ul>
 *   <li>GET  /api/admin/risk-events：分页查询，支持场景/主体/规则/决策/最近天数过滤；</li>
 *   <li>GET  /api/admin/risk-events/stats：按场景、规则、决策统计拦截与放行量；</li>
 *   <li>POST /api/admin/risk-events/{id}/review：人工复核 REVIEW 事件并写入复核字段。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin/risk-events")
@RequireRole(value = "ADMIN", message = "仅平台管理员可访问风控事件")
public class AdminRiskEventController {

    @Autowired
    private RiskEventService riskEventService;

    @GetMapping
    public Result<Page<RiskEvent>> list(
            @RequestParam(required = false) String scene,
            @RequestParam(required = false) String subjectType,
            @RequestParam(required = false) String subjectId,
            @RequestParam(required = false) String ruleCode,
            @RequestParam(required = false) String decision,
            @RequestParam(required = false) Integer days,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        return Result.success(riskEventService.page(scene, subjectType, subjectId,
                ruleCode, decision, days, page, size));
    }

    @GetMapping("/stats")
    public Result<RiskEventStatsVO> stats(
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(required = false) String scene) {
        return Result.success(riskEventService.stats(days, scene));
    }

    @PostMapping("/{id}/review")
    public Result<RiskEvent> review(@PathVariable Long id,
                                    @RequestBody(required = false) @Valid RiskEventReviewForm form) {
        String conclusion = form == null ? null : form.getConclusion();
        return Result.success(riskEventService.review(id, conclusion, UserContext.getUserId()));
    }
}
