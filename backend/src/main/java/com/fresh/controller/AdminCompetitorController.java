package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.dto.CompetitorBatchDetailVO;
import com.fresh.dto.CompetitorBatchImportForm;
import com.fresh.dto.CompetitorBatchVO;
import com.fresh.entity.CompetitorSkuSnapshot;
import com.fresh.entity.CompetitorStoreSnapshot;
import com.fresh.service.CompetitorSnapshotService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 平台管理端：竞品只读快照库（P0-4）。
 *
 * <ul>
 *   <li>GET  /api/admin/competitor/batches：批次列表，带差额与 DEGRADED 状态；</li>
 *   <li>GET  /api/admin/competitor/batches/{id}：批次详情 + 城市×业态对账；</li>
 *   <li>POST /api/admin/competitor/batches：导入一个采集批次（写入入口）；</li>
 *   <li>POST /api/admin/competitor/batches/seed：幂等导入 2026-11-07 首批实测数据；</li>
 *   <li>GET  /api/admin/competitor/stores：门店快照查询（默认最新批次）；</li>
 *   <li>GET  /api/admin/competitor/skus：SKU 样本查询（默认最新批次）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin/competitor")
@RequireRole(value = "ADMIN", message = "仅平台管理员可访问竞品快照库")
public class AdminCompetitorController {

    @Autowired
    private CompetitorSnapshotService competitorSnapshotService;

    @GetMapping("/batches")
    public Result<List<CompetitorBatchVO>> batches(@RequestParam(required = false) String competitor) {
        return Result.success(competitorSnapshotService.listBatches(competitor));
    }

    @GetMapping("/batches/{id}")
    public Result<CompetitorBatchDetailVO> batchDetail(@PathVariable Long id) {
        return Result.success(competitorSnapshotService.detail(id));
    }

    @PostMapping("/batches")
    public Result<CompetitorBatchVO> importBatch(@RequestBody @Valid CompetitorBatchImportForm form) {
        return Result.success(competitorSnapshotService.importBatch(form));
    }

    @PostMapping("/batches/seed")
    public Result<List<CompetitorBatchVO>> importSeed() {
        return Result.success(competitorSnapshotService.importSeed());
    }

    @GetMapping("/stores")
    public Result<Page<CompetitorStoreSnapshot>> stores(
            @RequestParam(required = false) Long batchId,
            @RequestParam(required = false) String competitor,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        return Result.success(competitorSnapshotService.pageStores(batchId, competitor, city, keyword, page, size));
    }

    @GetMapping("/skus")
    public Result<Page<CompetitorSkuSnapshot>> skus(
            @RequestParam(required = false) Long batchId,
            @RequestParam(required = false) String competitor,
            @RequestParam(required = false) String storeName,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        return Result.success(competitorSnapshotService.pageSkus(batchId, competitor, storeName, keyword, page, size));
    }
}
