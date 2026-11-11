package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.ScheduleZone;
import com.fresh.common.ScheduledLocked;
import com.fresh.entity.Product;
import com.fresh.entity.ProductBatch;
import com.fresh.entity.PresaleActivity;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.ProductBatchMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.BatchStockService;
import com.fresh.service.StockLogService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;

/**
 * 到期商品自动报废任务（生鲜损耗治理的「感知层自动化」）：
 * 定时扫描「已过期（到期日早于今天）且仍有库存」的商品，
 * 由系统自动扣减库存并记入 EXPIRE（过期报废）流水——无需人工登记。
 *
 * <p>与人工登记（{@link com.fresh.service.StockLogService#recordLoss}）的分工：</p>
 * <ul>
 *   <li>过期报废：由本任务<b>系统自动感知</b>（规则可判定，不该依赖人工）；</li>
 *   <li>破损损耗（挤压/变质等物理事件）：仍需人工登记（当前连头部平台也依赖人工盘点）。</li>
 * </ul>
 *
 * <p>事务设计（第五轮加固）：单个商品的「CAS 清库存 + 记流水」以编程式事务
 * （{@link TransactionTemplate}）包成原子单元——避免流水记录失败时库存已清零
 * 但无账可查的不一致；单个商品失败仅回滚自身，不影响本轮其余商品。</p>
 */
@Component
public class ExpiryWriteOffTask {

    private static final Logger log = LoggerFactory.getLogger(ExpiryWriteOffTask.class);

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private ProductBatchMapper batchMapper;

    @Autowired
    private BatchStockService batchStockService;

    @Autowired
    private StockLogService stockLogService;

    @Autowired
    private StockScanTask stockScanTask;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private PresaleActivityMapper presaleActivityMapper;

    /**
     * 一轮到期报废扫描。
     *
     * @return 本轮实际报废的批次数（管理端手动触发接口用该返回值反馈，定时调度忽略返回值）
     */
    @Scheduled(fixedDelayString = "${stock.expiry-writeoff-interval-ms:300000}")
    @ScheduledLocked(key = "expiry-writeoff", ttlSeconds = 240, fundCritical = true)
    public int autoWriteOff() {
        LocalDate today = ScheduleZone.today();
        // R-11：进行中的预售商品（产地未到货、库存为预售预约占位）不参与到期报废——
        // 否则预售商品 expiry_date 早于今天时会被清库存，用户预约下单直接失败。
        // 预售兜底口径：到期未到货由商家在预售活动管理中延期/下架，不走自动报废。
        List<Long> presaleProductIds = presaleActivityMapper.selectList(
                new LambdaQueryWrapper<PresaleActivity>()
                        .eq(PresaleActivity::getStatus, 1)
                        .gt(PresaleActivity::getEndTime, ScheduleZone.now()))
                .stream().map(PresaleActivity::getProductId).distinct().toList();
        // 只报废「已过期（严格早于今天）且仍有可用量」的批次；同商品的新批次不受影响
        List<ProductBatch> expired = batchMapper.selectList(new LambdaQueryWrapper<ProductBatch>()
                .gt(ProductBatch::getAvailableQty, 0)
                .isNotNull(ProductBatch::getExpiresAt)
                .lt(ProductBatch::getExpiresAt, today)
                .notIn(!presaleProductIds.isEmpty(), ProductBatch::getProductId, presaleProductIds));
        int written = 0;
        for (ProductBatch batch : expired) {
            try {
                Boolean done = transactionTemplate.execute(status -> {
                    // 事务内重读批次：扫描阶段拿到的快照可能已被其他出库/报废路径消耗，
                    // 用旧快照扣库存会造成商品库存与批次账实不符。
                    ProductBatch fresh = batchMapper.selectById(batch.getId());
                    if (fresh == null || fresh.getAvailableQty() == null || fresh.getAvailableQty() <= 0) {
                        return false;
                    }
                    Product p = productMapper.selectById(fresh.getProductId());
                    if (p == null) {
                        return false;
                    }
                    int batchQty = fresh.getAvailableQty();
                    int stock = p.getStock() == null ? 0 : p.getStock();
                    // 库存漂移保护：以当前批次可用量与当前商品库存取 min，最多扣到商品库存为 0
                    int deduct = Math.min(batchQty, stock);
                    // 先按读取到的 available_qty 做 CAS 清零：CAS 不中说明批次已被并发修改，
                    // 本轮直接跳过（不硬扣），留待下一轮按最新数量重新计算。
                    int batchUpdated = batchMapper.update(null, new LambdaUpdateWrapper<ProductBatch>()
                            .eq(ProductBatch::getId, fresh.getId())
                            .eq(ProductBatch::getAvailableQty, batchQty)
                            .set(ProductBatch::getAvailableQty, 0)
                            .set(ProductBatch::getStatus, 0));
                    if (batchUpdated == 0) {
                        return false;
                    }
                    if (deduct > 0) {
                        int updated = productMapper.update(null, new LambdaUpdateWrapper<Product>()
                                .eq(Product::getId, fresh.getProductId())
                                .ge(Product::getStock, deduct)
                                .setSql("stock = stock - " + deduct));
                        if (updated == 0) {
                            // 批次已 CAS 清零但库存扣减未命中：必须回滚整个事务，
                            // 否则会出现「批次已清、库存未扣」的账实不符。
                            throw new IllegalStateException("商品库存并发变化，回滚本轮报废");
                        }
                        stockLogService.record(fresh.getProductId(), -deduct, "EXPIRE", null,
                                "批次到期自动报废：批次 " + fresh.getBatchNo()
                                        + "，到期日 " + fresh.getExpiresAt(), null, fresh.getId());
                    }
                    return true;
                });
                if (Boolean.TRUE.equals(done)) {
                    written++;
                    log.info("批次到期自动报废: productId={}, batchNo={}, qty={}, expiryDate={}",
                            batch.getProductId(), batch.getBatchNo(), batch.getAvailableQty(),
                            batch.getExpiresAt());
                    try {
                        // 事务已提交：后续刷新失败不回滚报废，下一轮巡检会自愈
                        batchStockService.refreshProductExpiry(batch.getProductId());
                        stockScanTask.scanProduct(batch.getProductId());
                    } catch (Exception e) {
                        log.warn("批次报废已提交，后续刷新/预警复查失败（不影响报废结果）: batchId={}, cause={}",
                                batch.getId(), e.getMessage());
                    }
                }
            } catch (Exception e) {
                // 单批次失败不中断整轮：记录日志，其余批次继续处理
                log.error("批次到期自动报废失败（已回滚该批次）: batchId={}, productId={}",
                        batch.getId(), batch.getProductId(), e);
            }
        }
        return written;
    }
}
