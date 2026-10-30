package com.fresh.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.AdminCardKeyBatchForm;
import com.fresh.dto.CardKeyBatchVO;
import com.fresh.dto.CardKeyVO;
import com.fresh.service.CardKeyService;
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
 * 平台端卡密管理：建批次（批量生成码）、看批次核销统计、看/作废单码。
 * 整个模块需登录且角色为 ADMIN。
 */
@RestController
@RequestMapping("/api/admin/card-keys")
@RequireRole(value = "ADMIN", message = "仅平台管理员可访问该模块")
public class AdminCardKeyController {

    @Autowired
    private CardKeyService cardKeyService;

    /** 新建批次并生成卡密 */
    @PostMapping("/batches")
    public Result<CardKeyBatchVO> createBatch(@RequestBody @Valid AdminCardKeyBatchForm form) {
        Long operatorId = UserContext.getUserId();
        if (operatorId == null) {
            throw new BizException("请先登录");
        }
        return Result.success(cardKeyService.createBatch(form, operatorId));
    }

    /** 批次列表（分页 + 核销统计） */
    @GetMapping("/batches")
    public Result<Page<CardKeyBatchVO>> batches(@RequestParam(defaultValue = "1") long current,
                                                @RequestParam(defaultValue = "20") long size,
                                                @RequestParam(required = false) String keyword) {
        return Result.success(cardKeyService.pageBatches(current, size, keyword));
    }

    /** 停用批次并作废批内未兑换码（返回作废数量，与镜像同口径） */
    @PostMapping("/batches/{id}/revoke")
    public Result<java.util.Map<String, Object>> revokeBatch(@PathVariable Long id) {
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("revoked", cardKeyService.revokeBatch(id));
        return Result.success(data);
    }

    /** 单码列表（可按批次、状态过滤；status 支持 EXPIRED 派生态） */
    @GetMapping("/codes")
    public Result<Page<CardKeyVO>> codes(@RequestParam(required = false) Long batchId,
                                         @RequestParam(required = false) String status,
                                         @RequestParam(defaultValue = "1") long current,
                                         @RequestParam(defaultValue = "20") long size) {
        return Result.success(cardKeyService.pageCodes(current, size, batchId, status));
    }

    /** 作废单码 */
    @PostMapping("/codes/{id}/revoke")
    public Result<Void> revokeCode(@PathVariable Long id) {
        cardKeyService.revokeCode(id);
        return Result.success();
    }
}
