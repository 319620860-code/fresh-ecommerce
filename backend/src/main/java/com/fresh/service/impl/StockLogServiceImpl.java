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

    @Override
    public void record(Long productId, int changeQty, String bizType, String bizNo,
                       String remark, Long operatorId, Long batchId) {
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
        log.setOperatorId(operatorId);
        stockLogMapper.insert(log);
    }

    @Override
    @Transactional
    public void recordLoss(Long userId, Long productId, Integer quantity, String lossType, String reason) {
        Merchant m = resolveMerchant(userId);
        if (!"DAMAGE".equals(lossType) && !"EXPIRE".equals(lossType)) {
            throw new BizException("损耗类型不正确");
        }
        if (quantity == null || quantity <= 0) {
            throw new BizException("损耗数量必须大于 0");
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
        record(productId, -quantity, lossType, null,
                typeText + (reason == null || reason.isBlank() ? "" : "：" + reason), userId, batchId);
        // 损耗使库存下降 → 立即复查该商品预警，不等下一轮定时扫描
        stockScanTask.scanProduct(productId);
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
