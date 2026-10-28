package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.PurchaseBatchForm;
import com.fresh.dto.PurchaseBatchVO;
import com.fresh.dto.PurchaseStatsVO;
import com.fresh.dto.PurchaseVO;
import com.fresh.service.PurchaseService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 采购入库接口（进销存「进」环节）。整个模块需商家角色。
 */
@RestController
@RequestMapping("/api/merchant/purchases")
@RequireRole(value = "MERCHANT", message = "仅商家可访问该模块")
public class PurchaseController {

    @Autowired
    private PurchaseService purchaseService;

    /** 本店采购单分页 */
    @GetMapping
    public Result<Page<PurchaseVO>> list(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return Result.success(purchaseService.pageByUser(UserContext.getUserId(), status, page, size));
    }

    /** 新建采购单（待入库，可携带批次/保质期信息） */
    @PostMapping
    public Result<PurchaseVO> create(@RequestBody @Valid PurchaseForm form) {
        return Result.success(purchaseService.create(UserContext.getUserId(),
                form.getProductId(), form.getQuantity(), form.getSupplierId(), form.getSupplier(),
                form.getUnitPrice(), form.getBatchNo(), form.getProducedAt(), form.getExpiresAt(),
                form.getRemark()));
    }

    /** 待入库采购单：改供应商 / 采购单价（仅 PENDING） */
    @PutMapping("/{id}")
    public Result<PurchaseVO> updatePending(@PathVariable Long id, @RequestBody UpdateForm form) {
        return Result.success(purchaseService.updatePending(UserContext.getUserId(), id,
                form.getSupplierId(), form.getUnitPrice()));
    }

    /** 入库：库存 += 数量，并联动解除库存预警 */
    @PostMapping("/{id}/receive")
    public Result<PurchaseVO> receive(@PathVariable Long id) {
        return Result.success(purchaseService.receive(UserContext.getUserId(), id));
    }

    /** 作废：仅待入库可操作 */
    @PostMapping("/{id}/cancel")
    public Result<PurchaseVO> cancel(@PathVariable Long id) {
        return Result.success(purchaseService.cancel(UserContext.getUserId(), id));
    }

    /** 退货：已入库单按量退货，库存相应扣减 */
    @PostMapping("/{id}/return")
    public Result<PurchaseVO> returnPurchase(@PathVariable Long id, @RequestBody @Valid ReturnForm form) {
        return Result.success(purchaseService.returnPurchase(UserContext.getUserId(), id,
                form.getQuantity(), form.getReason()));
    }

    /** 批量建单：一次提交多行明细（≤20 行），供应商/备注批内共享，单号按「主单号-序号」归组 */
    @PostMapping("/batch")
    public Result<List<PurchaseVO>> batchCreate(@RequestBody @Valid PurchaseBatchForm form) {
        return Result.success(purchaseService.batchCreate(UserContext.getUserId(), form));
    }

    /** 采购统计：金额汇总 / 各状态单数 / 供应商供货排行 / 近 30 天趋势 */
    @GetMapping("/stats")
    public Result<PurchaseStatsVO> stats() {
        return Result.success(purchaseService.stats(UserContext.getUserId()));
    }

    /** 批次级视图（已入库批次按到期日升序，含剩余量与到期天数，支撑 FIFO 与临期精度） */
    @GetMapping("/batches")
    public Result<List<PurchaseBatchVO>> batches(@RequestParam(required = false) Long productId) {
        return Result.success(purchaseService.batches(UserContext.getUserId(), productId));
    }

    @Data
    public static class PurchaseForm {
        @NotNull(message = "请选择商品")
        private Long productId;

        @NotNull(message = "请填写采购数量")
        @Min(value = 1, message = "采购数量至少为 1")
        private Integer quantity;

        /** 供应商 ID（联动供应商档案，可空） */
        private Long supplierId;

        private String supplier;

        @DecimalMin(value = "0.01", message = "采购单价必须大于 0")
        private BigDecimal unitPrice;

        /** 批次号（选填，生鲜批次管理） */
        private String batchNo;

        /** 生产/采摘日期（选填） */
        private LocalDateTime producedAt;

        /** 到期日期（选填，驱动批次级临期） */
        private LocalDateTime expiresAt;

        private String remark;
    }

    @Data
    public static class UpdateForm {
        /** 供应商 ID；null 表示清空并显示「待选供应商」 */
        private Long supplierId;

        /** 采购单价；null 表示清空 */
        private BigDecimal unitPrice;
    }

    @Data
    public static class ReturnForm {
        @NotNull(message = "请填写退货数量")
        @Min(value = 1, message = "退货数量至少为 1")
        private Integer quantity;

        private String reason;
    }
}
