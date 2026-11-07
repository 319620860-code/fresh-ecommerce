package com.fresh.controller;

import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.dto.SeckillReconcileRowVO;
import com.fresh.dto.SeckillReconcileRunVO;
import com.fresh.service.SeckillReconcileService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 平台管理端：秒杀库存对账日报（P2）。
 *
 * <ul>
 *   <li>GET  /api/admin/seckill-reconcile/preview：实时计算当前对账报告（不写事件）；</li>
 *   <li>GET  /api/admin/seckill-reconcile/history：查询历史对账（data_quality_event 中的日对账记录）；</li>
 *   <li>POST /api/admin/seckill-reconcile/run：手工执行一次对账（演示/验收复跑，与每日 02:10 任务同一实现）。</li>
 * </ul>
 *
 * <p>差异超过阈值的活动会以 WARN/BLOCK 写入数据质量事件中心
 * （{@code GET /api/admin/data-quality/events?ruleCode=SECKILL_STOCK_DIFF} 即可看到）。</p>
 */
@RestController
@RequestMapping("/api/admin/seckill-reconcile")
@RequireRole(value = "ADMIN", message = "仅平台管理员可查看秒杀库存对账日报")
public class AdminSeckillReconcileController {

    @Autowired
    private SeckillReconcileService seckillReconcileService;

    @GetMapping("/preview")
    public Result<List<SeckillReconcileRowVO>> preview() {
        return Result.success(seckillReconcileService.preview());
    }

    @GetMapping("/history")
    public Result<List<SeckillReconcileRowVO>> history(
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(required = false) Long activityId) {
        return Result.success(seckillReconcileService.history(days, activityId));
    }

    @PostMapping("/run")
    public Result<SeckillReconcileRunVO> run() {
        return Result.success(seckillReconcileService.run());
    }
}
