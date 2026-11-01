package com.fresh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.StockHealthVO;
import com.fresh.dto.StockLogVO;
import com.fresh.entity.Product;
import com.fresh.entity.StockLog;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.StockLogService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 库存流水接口（进销存「账」）。整个模块需商家角色。
 */
@RestController
@RequestMapping("/api/merchant/stock-logs")
@RequireRole(value = "MERCHANT", message = "仅商家可访问该模块")
public class StockLogController {

    @Autowired
    private StockLogService stockLogService;

    @Autowired
    private ProductMapper productMapper;

    /** 本店库存流水分页（可按商品/业务类型筛选） */
    @GetMapping
    public Result<Page<StockLogVO>> page(
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) String bizType,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        IPage<StockLog> result = stockLogService.pageByMerchant(
                UserContext.getUserId(), productId, bizType, (int) page, (int) size);

        // 批量补商品名
        Set<Long> productIds = result.getRecords().stream()
                .map(StockLog::getProductId).filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> nameMap = productIds.isEmpty() ? Map.of()
                : productMapper.selectBatchIds(productIds).stream()
                        .collect(Collectors.toMap(Product::getId, Product::getName, (a, b) -> a));

        Map<String, String> bizTextMap = new HashMap<>();
        bizTextMap.put("ORDER_RESERVE", "下单预占");
        bizTextMap.put("ORDER_CANCEL", "取消回补");
        bizTextMap.put("PURCHASE_IN", "采购入库");
        bizTextMap.put("MANUAL", "后台调整");
        bizTextMap.put("DAMAGE", "损耗出库");
        bizTextMap.put("EXPIRE", "过期报废");

        List<StockLogVO> records = result.getRecords().stream().map(log -> {
            StockLogVO vo = new StockLogVO();
            vo.setId(log.getId());
            vo.setProductId(log.getProductId());
            vo.setProductName(nameMap.getOrDefault(log.getProductId(), "商品#" + log.getProductId()));
            vo.setChangeQty(log.getChangeQty());
            vo.setBeforeStock(log.getBeforeStock());
            vo.setAfterStock(log.getAfterStock());
            vo.setBizType(log.getBizType());
            vo.setBizTypeText(bizTextMap.getOrDefault(log.getBizType(), log.getBizType()));
            vo.setBizNo(log.getBizNo());
            vo.setRemark(log.getRemark());
            vo.setCreatedAt(log.getCreatedAt());
            return vo;
        }).toList();

        Page<StockLogVO> voPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(records);
        return Result.success(voPage);
    }

    /**
     * 登记损耗出库 / 过期报废（生鲜损耗治理）。
     * 扣减库存并记负向流水，同时立即复查该商品预警。
     */
    @PostMapping("/loss")
    public Result<Void> recordLoss(@RequestBody @Valid LossForm form) {
        stockLogService.recordLoss(UserContext.getUserId(), form.getProductId(),
                form.getQuantity(), form.getLossType(), form.getReason(), form.getReasonCode());
        return Result.success();
    }

    /**
     * 损耗结构表已挪到 MerchantConsoleController（GET /api/merchant/loss/structure）：
     * 本类的类级前缀是 /api/merchant/stock-logs，放在这里就成了镜像与前端都调不到的路径。
     */

    /** 库存健康度：损耗率（损耗/采购入库）与缺货风险（3 天内断货占比）双向对比 */
    @GetMapping("/health")
    public Result<StockHealthVO> health() {
        return Result.success(stockLogService.health(UserContext.getUserId()));
    }

    /** 损耗登记表单 */
    @Data
    public static class LossForm {

        @NotNull(message = "请选择商品")
        private Long productId;

        @NotNull(message = "请填写损耗数量")
        @Min(value = 1, message = "损耗数量必须大于 0")
        private Integer quantity;

        /** DAMAGE-损耗出库（破损变质等） EXPIRE-过期报废 */
        @NotBlank(message = "请选择损耗类型")
        private String lossType;

        private String reason;

        /** 报损原因码（结构化归因）：INCOMING_QUALITY/STORAGE/SLOW_SHELF/OVER_ORDER/CUSTOMER */
        private String reasonCode;
    }
}
