package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.dto.ProductLossVO;
import com.fresh.dto.StockHealthVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.entity.SalesDaily;
import com.fresh.entity.StockLog;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.mapper.StatsMapper;
import com.fresh.mapper.StockLogMapper;
import com.fresh.service.StockLogService;
import com.fresh.task.StockScanTask;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 库存流水实现：record 内部以当前数据库库存作为 after_stock，反推 before_stock。
 *
 * <p>损耗治理相关：{@link #recordLoss} 提供人工登记损耗（破损/报废）并联动预警复查；
 * {@link #health} 汇总「损耗率 vs 缺货风险」两个方向的失衡，用于指导补货策略。</p>
 */
@Service
public class StockLogServiceImpl implements StockLogService {

    /** 缺货风险判定阈值：预计可售天数低于该值即视为缺货风险 */
    private static final double STOCKOUT_RISK_DAYS = 3.0;

    /** 行业平均损耗率参考值（%），用于健康度结论判定 */
    private static final double INDUSTRY_LOSS_RATE = 8.0;

    @Autowired
    private StockLogMapper stockLogMapper;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private SalesDailyMapper salesDailyMapper;

    @Autowired
    private StatsMapper statsMapper;

    @Autowired
    private StockScanTask stockScanTask;

    @Autowired
    private com.fresh.service.BatchStockService batchStockService;

    @Autowired
    private com.fresh.mapper.NotificationMapper notificationMapper;

    @Autowired
    private com.fresh.service.NotificationService notificationService;

    @Override
    public void record(Long productId, int changeQty, String bizType, String bizNo,
                       String remark, Long operatorId, Long batchId) {
        record(productId, changeQty, bizType, bizNo, remark, operatorId, batchId, null);
    }

    @Override
    @Transactional
    public void record(Long productId, int changeQty, String bizType, String bizNo,
                       String remark, Long operatorId, Long batchId, String reasonCode) {
        if (productId == null || changeQty == 0) {
            return;
        }
        Product p = productMapper.selectById(productId);
        if (p == null) {
            return;
        }
        int after = p.getStock() == null ? 0 : p.getStock();
        int before = after - changeQty;
        StockLog log = new StockLog();
        log.setMerchantId(p.getMerchantId());
        log.setProductId(productId);
        log.setBatchId(batchId);
        log.setChangeQty(changeQty);
        log.setBeforeStock(before);
        log.setAfterStock(after);
        log.setBizType(bizType);
        log.setBizNo(bizNo);
        log.setRemark(remark);
        log.setReasonCode(reasonCode);
        log.setOperatorId(operatorId);
        stockLogMapper.insert(log);

        // 到货提醒触发器：断货→有货的那一刻通知所有登记过的用户，并注销这次订阅。
        // 登记侧（ProductServiceImpl#registerArrivalReminder）只写了一条
        // bizNo=ARRIVAL:{userId}:{productId} 的「已登记」站内信，此前全仓无人读取——
        // 用户点了提醒、商家补了货，谁也不会收到通知。此处补上消费方，
        // 与镜像 lib/domain.js#notifyArrivalReminders 同口径。
        if (before <= 0 && after > 0) {
            notifyArrivalReminders(p);
        }
    }

    /** 恢复供应时扇出到货提醒；任何异常都不影响库存流水主流程 */
    private void notifyArrivalReminders(Product p) {
        try {
            List<com.fresh.entity.Notification> subs = notificationMapper.selectList(
                    new LambdaQueryWrapper<com.fresh.entity.Notification>()
                            .likeRight(com.fresh.entity.Notification::getBizNo, "ARRIVAL:")
                            .likeLeft(com.fresh.entity.Notification::getBizNo, ":" + p.getId()));
            for (com.fresh.entity.Notification s : subs) {
                String[] parts = String.valueOf(s.getBizNo()).split(":");
                if (parts.length < 3) {
                    continue;
                }
                Long uid;
                try {
                    uid = Long.valueOf(parts[1]);
                } catch (NumberFormatException ignored) {
                    continue;
                }
                notificationService.create(uid, "STOCK", "你关注的商品已到货",
                        "「" + p.getName() + "」已恢复供应（当前库存 " + p.getStock() + " 件），可以下单了。",
                        // bizNo 每次触发都不同：订阅已按「触发即注销」保证不重复，若沿用固定
                        // bizNo，第二次到货会被幂等判重丢弃，用户再也收不到提醒
                        "ARRIVAL_FIRED:" + uid + ":" + p.getId() + ":" + System.currentTimeMillis(),
                        "/product/" + p.getId());
                // 订阅是一次性的：触发即注销，避免同一商品反复打扰
                notificationMapper.deleteById(s.getId());
            }
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(StockLogServiceImpl.class)
                    .warn("到货提醒扇出失败（不影响库存流水）: productId={}, err={}", p.getId(), e.getMessage());
        }
    }

    @Override
    @Transactional
    public void recordLoss(Long userId, Long productId, Integer quantity, String lossType, String reason) {
        recordLoss(userId, productId, quantity, lossType, reason, null);
    }

    @Override
    @Transactional
    public void recordLoss(Long userId, Long productId, Integer quantity, String lossType,
                           String reason, String reasonCode) {
        Merchant m = resolveMerchant(userId);
        if (!"DAMAGE".equals(lossType) && !"EXPIRE".equals(lossType)) {
            throw new BizException("损耗类型不正确");
        }
        if (quantity == null || quantity <= 0) {
            throw new BizException("损耗数量必须大于 0");
        }
        // 原因码必须结构化：自由文本只能统计"损耗了多少"，出不了"该改哪一环"的结论
        String code = com.fresh.algorithm.LossReasons.normalize(reasonCode);
        if (reasonCode != null && !reasonCode.isBlank() && code == null) {
            throw new BizException("报损原因不在枚举内，请重新选择");
        }
        Product p = productMapper.selectById(productId);
        if (p == null || !Objects.equals(p.getMerchantId(), m.getId())) {
            throw new BizException("商品不存在或无权操作");
        }
        // 先对齐批次（存量库存可能尚未建批次），再扣商品库存，最后按 FEFO 扣批次
        batchStockService.ensureBatches(p);
        // 乐观锁扣减：库存不足时拒绝，避免把库存登记成负数
        int deducted = productMapper.update(null, new LambdaUpdateWrapper<Product>()
                .eq(Product::getId, productId)
                .ge(Product::getStock, quantity)
                .setSql("stock = stock - " + quantity));
        if (deducted == 0) {
            throw new BizException("当前库存不足，无法登记该数量的损耗");
        }
        Long batchId = batchStockService.deductManual(productId, quantity);
        String typeText = "EXPIRE".equals(lossType) ? "过期报废" : "损耗出库";
        String label = code == null ? null : com.fresh.algorithm.LossReasons.label(code);
        String note = reason == null || reason.isBlank() ? "" : "：" + reason;
        // 只选原因不写备注时，备注自动落原因标签，避免流水里只剩"损耗出库"四个字
        String remark = label == null
                ? typeText + note
                : (note.isEmpty() ? label : label + note);
        record(productId, -quantity, lossType, null, remark, userId, batchId, code);
        // 损耗使库存下降 → 立即复查该商品预警，不等下一轮定时扫描
        stockScanTask.scanProduct(productId);
    }

    @Override
    public com.fresh.algorithm.LossReasons.Structure lossStructure(Long userId, Integer days) {
        Merchant m = resolveMerchant(userId);
        int window = days == null || days <= 0 ? 30 : Math.min(365, days);
        List<StockLog> logs = stockLogMapper.selectList(new LambdaQueryWrapper<StockLog>()
                .eq(StockLog::getMerchantId, m.getId())
                .in(StockLog::getBizType, List.of("DAMAGE", "EXPIRE")));
        List<com.fresh.algorithm.LossReasons.LossRow> rows = new ArrayList<>();
        java.util.Map<Long, Double> costOf = new java.util.HashMap<>();
        java.util.Map<Long, String> nameOf = new java.util.HashMap<>();
        for (StockLog l : logs) {
            rows.add(new com.fresh.algorithm.LossReasons.LossRow(l.getProductId(), l.getBizType(),
                    l.getChangeQty(), l.getReasonCode(), l.getCreatedAt()));
        }
        if (!rows.isEmpty()) {
            for (Product p : productMapper.selectBatchIds(rows.stream()
                    .map(com.fresh.algorithm.LossReasons.LossRow::productId).distinct().toList())) {
                costOf.put(p.getId(), p.getCostPrice() == null
                        ? (p.getPrice() == null ? 0 : p.getPrice().doubleValue()) : p.getCostPrice().doubleValue());
                nameOf.put(p.getId(), p.getName());
            }
        }
        return com.fresh.algorithm.LossReasons.structure(rows, costOf, nameOf, LocalDate.now(), window);
    }

    @Autowired
    private com.fresh.mapper.ProductBatchMapper productBatchMapper;

    @Autowired
    private com.fresh.mapper.OrderItemBatchMapper orderItemBatchMapper;

    /**
     * 损耗机制指标：临期去化率与到期报废率。
     *
     * <p>销量按 {@code order_item_batch} 的批次归属回摊（先进先出记账时已落库），报废按
     * {@code stock_log} 的 EXPIRE/DAMAGE 且带 batch_id 的流水；两边都落到同一个批次上，
     * 去化率才是"这批货卖掉多少"而不是"这个商品卖了多少"。</p>
     */
    @Override
    public com.fresh.algorithm.LossMetrics.Summary lossMetrics(Long userId, Integer days) {
        Merchant m = resolveMerchant(userId);
        int window = days == null || days <= 0 ? 30 : Math.min(365, days);
        List<com.fresh.entity.ProductBatch> batches = productBatchMapper.selectList(
                new LambdaQueryWrapper<com.fresh.entity.ProductBatch>()
                        .eq(com.fresh.entity.ProductBatch::getMerchantId, m.getId()));
        if (batches.isEmpty()) {
            return com.fresh.algorithm.LossMetrics.measure(List.of(), Map.of(), LocalDate.now(), window);
        }
        List<Long> batchIds = batches.stream().map(com.fresh.entity.ProductBatch::getId).toList();

        Map<Long, Integer> soldBy = new java.util.HashMap<>();
        for (com.fresh.entity.OrderItemBatch link : orderItemBatchMapper.selectList(
                new LambdaQueryWrapper<com.fresh.entity.OrderItemBatch>()
                        .in(com.fresh.entity.OrderItemBatch::getBatchId, batchIds))) {
            soldBy.merge(link.getBatchId(), link.getQuantity() == null ? 0 : link.getQuantity(), Integer::sum);
        }
        Map<Long, Integer> wastedBy = new java.util.HashMap<>();
        for (StockLog l : stockLogMapper.selectList(new LambdaQueryWrapper<StockLog>()
                .eq(StockLog::getMerchantId, m.getId())
                .in(StockLog::getBizType, List.of("DAMAGE", "EXPIRE"))
                .isNotNull(StockLog::getBatchId))) {
            if (l.getBatchId() == null) {
                continue;
            }
            wastedBy.merge(l.getBatchId(), Math.abs(l.getChangeQty() == null ? 0 : l.getChangeQty()), Integer::sum);
        }

        List<com.fresh.algorithm.LossMetrics.Batch> rows = new ArrayList<>();
        for (com.fresh.entity.ProductBatch b : batches) {
            rows.add(new com.fresh.algorithm.LossMetrics.Batch(b.getId(), b.getProductId(),
                    b.getQuantity(), b.getAvailableQty(), b.getExpiresAt(), b.getUnitCost(),
                    soldBy.getOrDefault(b.getId(), 0), wastedBy.getOrDefault(b.getId(), 0)));
        }
        Map<Long, String> nameOf = new java.util.HashMap<>();
        for (Product p : productMapper.selectBatchIds(rows.stream()
                .map(com.fresh.algorithm.LossMetrics.Batch::productId).distinct().toList())) {
            nameOf.put(p.getId(), p.getName());
        }
        return com.fresh.algorithm.LossMetrics.measure(rows, nameOf, LocalDate.now(), window);
    }

    @Override
    public IPage<StockLog> pageByMerchant(Long userId, Long productId, String bizType, int page, int size) {
        Merchant m = resolveMerchant(userId);
        LambdaQueryWrapper<StockLog> wrapper = new LambdaQueryWrapper<StockLog>()
                .eq(StockLog::getMerchantId, m.getId())
                .eq(productId != null, StockLog::getProductId, productId)
                .eq(bizType != null && !bizType.isBlank(), StockLog::getBizType, bizType)
                .orderByDesc(StockLog::getCreatedAt)
                .orderByDesc(StockLog::getId);
        return stockLogMapper.selectPage(new Page<>(page, size), wrapper);
    }

    @Override
    public IPage<StockLog> pageByProduct(Long productId, String bizType, int page, int size) {
        // 管理端视角：只按商品过滤，不再限商家归属
        LambdaQueryWrapper<StockLog> wrapper = new LambdaQueryWrapper<StockLog>()
                .eq(StockLog::getProductId, productId)
                .eq(bizType != null && !bizType.isBlank(), StockLog::getBizType, bizType)
                .orderByDesc(StockLog::getCreatedAt)
                .orderByDesc(StockLog::getId);
        return stockLogMapper.selectPage(new Page<>(page, size), wrapper);
    }

    @Override
    public StockHealthVO health(Long userId) {
        Merchant m = resolveMerchant(userId);
        // ① 损耗侧：按商品统计损耗量与损耗率（多表关联查询）
        List<ProductLossVO> lossList = statsMapper.productLossByMerchant(m.getId());
        long lossQty = lossList.stream().mapToLong(x -> x.getLossQty() == null ? 0L : x.getLossQty()).sum();
        long inQty = lossList.stream().mapToLong(x -> x.getInQty() == null ? 0L : x.getInQty()).sum();

        StockHealthVO vo = new StockHealthVO();
        vo.setLossQty(lossQty);
        vo.setInQty(inQty);
        vo.setLossRate(inQty > 0
                ? BigDecimal.valueOf(lossQty * 100.0 / inQty).setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO);
        vo.setTopLoss(lossList.stream().limit(5).toList());

        // ② 缺货侧：在售商品中「预计可售天数 < 3 天」的数量与占比（日均销量取近 14 天）
        List<Product> onSale = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getMerchantId, m.getId())
                .eq(Product::getStatus, 1));
        Map<Long, Double> avgMap = avgDailyByMerchant(onSale);
        LocalDate today = LocalDate.now();
        LocalDate expiringLimit = today.plusDays(7);
        int stockoutRisk = 0;
        int expiring = 0;
        for (Product p : onSale) {
            double avg = avgMap.getOrDefault(p.getId(), 0.0);
            int stock = p.getStock() == null ? 0 : p.getStock();
            if (avg > 0 && stock / avg < STOCKOUT_RISK_DAYS) {
                stockoutRisk++;
            }
            LocalDate exp = p.getExpiryDate();
            if (exp != null && !exp.isBefore(today) && !exp.isAfter(expiringLimit)) {
                expiring++;
            }
        }
        vo.setOnSaleCount(onSale.size());
        vo.setStockoutRiskCount(stockoutRisk);
        vo.setStockoutRiskRate(onSale.isEmpty()
                ? BigDecimal.ZERO
                : BigDecimal.valueOf(stockoutRisk * 100.0 / onSale.size()).setScale(2, RoundingMode.HALF_UP));
        vo.setExpiringCount(expiring);
        vo.setConclusion(conclusion(vo.getLossRate().doubleValue(), vo.getStockoutRiskRate().doubleValue(),
                stockoutRisk, expiring));
        return vo;
    }

    /** 按商品汇总近 14 天日均销量（件/天） */
    private Map<Long, Double> avgDailyByMerchant(List<Product> products) {
        List<Long> ids = products.stream().map(Product::getId).toList();
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        LocalDate today = LocalDate.now();
        List<SalesDaily> rows = salesDailyMapper.selectList(new LambdaQueryWrapper<SalesDaily>()
                .in(SalesDaily::getProductId, ids)
                .ge(SalesDaily::getStatDate, today.minusDays(14))
                .lt(SalesDaily::getStatDate, today));
        Map<Long, Integer> sumMap = rows.stream().collect(Collectors.toMap(
                SalesDaily::getProductId,
                r -> r.getQuantity() == null ? 0 : r.getQuantity(),
                Integer::sum));
        return sumMap.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue() / 14.0));
    }

    /** 健康度结论：把两个方向的失衡翻译成人话，并给出可执行建议 */
    private String conclusion(double lossRate, double stockoutRiskRate, int stockoutRisk, int expiring) {
        boolean lossSide = lossRate >= INDUSTRY_LOSS_RATE;
        boolean stockoutSide = stockoutRiskRate >= 20.0;
        if (lossSide && stockoutSide) {
            return "双侧失衡：损耗率 " + lossRate + "% 高于行业平均 " + (int) INDUSTRY_LOSS_RATE
                    + "%，同时有 " + stockoutRisk + " 个商品面临断货。说明商品结构或需求预测偏差较大，"
                    + "建议按单品重新校准补货点（区分快销/慢销），而非整体加量或减量。";
        }
        if (lossSide) {
            return "偏向损耗侧：损耗率 " + lossRate + "% 高于行业平均 " + (int) INDUSTRY_LOSS_RATE
                    + "%，当前有 " + expiring + " 个商品处于临期。建议缩短补货周期、降低单次补货量，"
                    + "并对临期商品提前折扣出清（参考头部平台「早 7 点预测能否售罄 → 卖不完即阶梯降价」）。";
        }
        if (stockoutSide) {
            return "偏向缺货侧：缺货风险商品占比 " + stockoutRiskRate + "%（" + stockoutRisk
                    + " 个商品预计 3 天内断货）。建议提高安全库存或缩短采购周期；"
                    + "注意此时不宜再压缩库存，缺货造成的销售损失通常大于损耗成本。";
        }
        return "相对均衡：损耗率 " + lossRate + "% 低于行业平均 " + (int) INDUSTRY_LOSS_RATE
                + "%，缺货风险占比 " + stockoutRiskRate + "%。当前补货策略处于合理区间，可保持并持续观察。";
    }

    /** 由 userId 解析商家（与商家中心其它接口一致） */
    private Merchant resolveMerchant(Long userId) {
        Merchant m = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用");
        }
        return m;
    }
}
