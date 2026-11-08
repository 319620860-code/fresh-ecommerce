package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.ExpiryWindow;
import com.fresh.dto.AdminBatchVO;
import com.fresh.dto.AdminInventoryDetailVO;
import com.fresh.dto.AdminInventoryRowVO;
import com.fresh.dto.AdminStockLogVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.entity.ProductBatch;
import com.fresh.entity.StockLog;
import com.fresh.entity.User;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.AdminInventoryService;
import com.fresh.service.BatchStockService;
import com.fresh.service.StockLogService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 平台管理端库存总览：商品级聚合 + 批次/流水明细。
 *
 * <p>与商家端共用 {@link BatchStockService} / {@link StockLogService} 与
 * {@link ExpiryWindow}（D-3 临期口径），本类只去掉商家归属限制。</p>
 */
@Service
public class AdminInventoryServiceImpl implements AdminInventoryService {

    /** 与 StockAlertServiceImpl 保持一致：商品未配置预警阈值时按 10 件 */
    private static final int DEFAULT_ALERT_THRESHOLD = 10;

    private static final Map<String, String> BIZ_TYPE_TEXT = Map.of(
            "ORDER_RESERVE", "下单预占",
            "ORDER_CANCEL", "取消回补",
            "PURCHASE_IN", "采购入库",
            "MANUAL", "后台调整",
            "DAMAGE", "损耗出库",
            "EXPIRE", "过期报废",
            "REFUND_PARTIAL", "部分退款回补"
    );

    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private BatchStockService batchStockService;
    @Autowired
    private StockLogService stockLogService;

    @Override
    public Page<AdminInventoryRowVO> page(String keyword, Long merchantId, Boolean lowOnly,
                                          long page, long size) {
        LambdaQueryWrapper<Product> wrapper = new LambdaQueryWrapper<Product>()
                .orderByDesc(Product::getId);
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            wrapper.like(Product::getName, kw);
        }
        if (merchantId != null) {
            wrapper.eq(Product::getMerchantId, merchantId);
        }
        if (Boolean.TRUE.equals(lowOnly)) {
            // 缺货 + 低库存：库存 <= 生效阈值（未配置时按 10）
            wrapper.apply("stock <= COALESCE(alert_threshold, " + DEFAULT_ALERT_THRESHOLD + ")");
        }
        Page<Product> productPage = productMapper.selectPage(new Page<>(page, size), wrapper);
        Page<AdminInventoryRowVO> voPage =
                new Page<>(productPage.getCurrent(), productPage.getSize(), productPage.getTotal());
        if (productPage.getRecords().isEmpty()) {
            return voPage;
        }

        List<Long> productIds = productPage.getRecords().stream().map(Product::getId).toList();
        Map<Long, List<ProductBatch>> batchMap = batchStockService.listByProducts(productIds).stream()
                .collect(Collectors.groupingBy(ProductBatch::getProductId));
        Map<Long, String> merchantNames = merchantNames(productPage.getRecords());

        LocalDate today = com.fresh.common.ScheduleZone.today();
        voPage.setRecords(productPage.getRecords().stream()
                .map(p -> toRow(p, batchMap.getOrDefault(p.getId(), List.of()),
                        merchantNames.get(p.getMerchantId()), today))
                .toList());
        return voPage;
    }

    @Override
    public AdminInventoryDetailVO detail(Long productId, int logPage, int logSize) {
        Product product = productMapper.selectById(productId);
        if (product == null) {
            throw new BizException("商品不存在");
        }
        LocalDate today = com.fresh.common.ScheduleZone.today();
        List<ProductBatch> batches = batchStockService.listByProduct(productId);
        Map<Long, String> merchantNames = merchantNames(List.of(product));

        AdminInventoryDetailVO vo = new AdminInventoryDetailVO();
        vo.setProduct(toRow(product, batches, merchantNames.get(product.getMerchantId()), today));
        vo.setBatches(batches.stream().map(b -> toBatch(b, today)).toList());

        var logPageData = stockLogService.pageByProduct(productId, null, logPage, logSize);
        List<StockLog> logs = logPageData.getRecords();
        Map<Long, String> operators = operatorNames(logs);
        Page<AdminStockLogVO> logVos =
                new Page<>(logPageData.getCurrent(), logPageData.getSize(), logPageData.getTotal());
        logVos.setRecords(logs.stream().map(l -> toLog(l, operators.get(l.getOperatorId()))).toList());
        vo.setLogs(logVos);
        return vo;
    }

    // ---------- 装配 ----------

    private AdminInventoryRowVO toRow(Product p, List<ProductBatch> batches, String merchantName, LocalDate today) {
        int stock = p.getStock() == null ? 0 : p.getStock();
        int threshold = p.getAlertThreshold() == null || p.getAlertThreshold() < 1
                ? DEFAULT_ALERT_THRESHOLD : p.getAlertThreshold();

        int sellableQty = 0;
        int nearExpiry = 0;
        LocalDate earliest = null;
        for (ProductBatch b : batches) {
            if (b.getStatus() != null && b.getStatus() == 1) {
                int available = b.getAvailableQty() == null ? 0 : b.getAvailableQty();
                sellableQty += available;
                // D-3 临期：可售且仍有可用量，到期日落在今天 ~ 今天+3 天
                if (available > 0 && ExpiryWindow.isNearExpiry(b.getExpiresAt(), today)) {
                    nearExpiry++;
                }
                // 最早到期日只取可售批次：已过期/已报废批次的日期对补货判断没有意义
                if (available > 0 && b.getExpiresAt() != null
                        && (earliest == null || b.getExpiresAt().isBefore(earliest))) {
                    earliest = b.getExpiresAt();
                }
            }
        }

        AdminInventoryRowVO row = new AdminInventoryRowVO();
        row.setProductId(p.getId());
        row.setProductName(p.getName());
        row.setProductImage(p.getMainImage());
        row.setMerchantId(p.getMerchantId());
        row.setMerchantName(merchantName);
        row.setStock(stock);
        row.setSellableBatchQty(sellableQty);
        row.setNearExpiryBatchCount(nearExpiry);
        row.setOutOfStock(stock <= 0);
        row.setLowStock(stock > 0 && stock <= threshold);
        row.setAlertThreshold(threshold);
        row.setExpiryDate(earliest != null ? earliest : p.getExpiryDate());
        row.setStatus(p.getStatus());
        return row;
    }

    private AdminBatchVO toBatch(ProductBatch b, LocalDate today) {
        int quantity = b.getQuantity() == null ? 0 : b.getQuantity();
        int available = b.getAvailableQty() == null ? 0 : b.getAvailableQty();
        AdminBatchVO vo = new AdminBatchVO();
        vo.setId(b.getId());
        vo.setBatchNo(b.getBatchNo());
        vo.setUnitCost(b.getUnitCost());
        vo.setStockedAt(b.getCreatedAt());
        vo.setExpiresAt(b.getExpiresAt());
        vo.setQuantity(quantity);
        vo.setAvailableQty(available);
        vo.setSoldQty(Math.max(0, quantity - available));
        vo.setDaysLeft(ExpiryWindow.daysLeft(b.getExpiresAt(), today));
        vo.setStatus(b.getStatus());
        vo.setStatusText(batchStatusText(b, today));
        return vo;
    }

    /** 可售 / 已过期 / 已报废（日期先判：过期批次不论 status 都显示已过期） */
    private String batchStatusText(ProductBatch b, LocalDate today) {
        if (b.getExpiresAt() != null && b.getExpiresAt().isBefore(today)) {
            return "已过期";
        }
        if (b.getStatus() != null && b.getStatus() == 0) {
            return "已报废";
        }
        return "可售";
    }

    private AdminStockLogVO toLog(StockLog l, String operatorName) {
        AdminStockLogVO vo = new AdminStockLogVO();
        vo.setId(l.getId());
        vo.setBatchId(l.getBatchId());
        vo.setChangeQty(l.getChangeQty());
        vo.setBeforeStock(l.getBeforeStock());
        vo.setAfterStock(l.getAfterStock());
        vo.setBizType(l.getBizType());
        // BIZ_TYPE_TEXT 是不可变 Map，空业务类型直接透传，避免 get(null) 抛 NPE
        vo.setBizTypeText(l.getBizType() == null
                ? null : BIZ_TYPE_TEXT.getOrDefault(l.getBizType(), l.getBizType()));
        vo.setBizNo(l.getBizNo());
        vo.setRemark(l.getRemark());
        vo.setReasonCode(l.getReasonCode());
        vo.setOperatorId(l.getOperatorId());
        vo.setOperatorName(operatorName == null || operatorName.isBlank() ? "系统" : operatorName);
        vo.setCreatedAt(l.getCreatedAt());
        return vo;
    }

    private Map<Long, String> merchantNames(List<Product> products) {
        Set<Long> ids = products.stream().map(Product::getMerchantId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        if (ids.isEmpty()) {
            // 不能用 Map.of()：不可变 Map 的 get(null) 会抛 NPE，而历史商品可能没有商家归属
            return java.util.Collections.emptyMap();
        }
        return merchantMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getId,
                        m -> m.getShopName() == null ? "商家 #" + m.getId() : m.getShopName(),
                        (a, b) -> a));
    }

    private Map<Long, String> operatorNames(List<StockLog> logs) {
        Set<Long> ids = logs.stream().map(StockLog::getOperatorId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        if (ids.isEmpty()) {
            // 系统流水（定时报废等）没有操作人；Map.of() 的 get(null) 会抛 NPE
            return java.util.Collections.emptyMap();
        }
        return userMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(User::getId,
                        u -> StringUtils.hasText(u.getNickname()) ? u.getNickname() : u.getUsername(),
                        (a, b) -> a));
    }
}
