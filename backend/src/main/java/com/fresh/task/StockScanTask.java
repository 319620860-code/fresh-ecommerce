package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.ScheduledLocked;
import com.fresh.entity.Product;
import com.fresh.entity.StockAlert;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.StockAlertMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 库存预警扫描任务（生鲜特色）：
 * 定时扫描全部上架商品，自动生成两类预警——
 *   1. 低库存：库存 &le; 预警阈值（alertThreshold，默认 10）且无待处理的低库存预警；
 *   2. 临期：到期日（expiryDate）在今后 N 天内（默认 7）且无待处理的临期预警。
 * 同一商品同一类型只保留一条 PENDING 预警（去重，避免刷屏）；
 * 补货入库（PurchaseServiceImpl）会把 PENDING 预警置为已处理，预警随之自动解除。
 */
@Component
public class StockScanTask {

    private static final Logger log = LoggerFactory.getLogger(StockScanTask.class);

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private StockAlertMapper stockAlertMapper;

    /** 临期预警提前天数 */
    @Value("${stock.alert.expiring-days:7}")
    private int expiringDays;

    /** 扫描间隔（毫秒） */
    @Value("${stock.alert.scan-interval-ms:300000}")
    private long scanIntervalMs;

    @Scheduled(fixedDelayString = "${stock.alert.scan-interval-ms:300000}")
    @ScheduledLocked(key = "stock-scan", ttlSeconds = 240)
    public void scanStockAlerts() {
        List<Product> products = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getStatus, 1));
        int lowCreated = 0;
        int expiringCreated = 0;
        for (Product p : products) {
            int[] created = scanProduct(p);
            lowCreated += created[0];
            expiringCreated += created[1];
        }
        if (lowCreated > 0 || expiringCreated > 0) {
            log.info("库存预警扫描完成: 新增低库存 {} 条, 临期 {} 条", lowCreated, expiringCreated);
        }
    }

    /**
     * 扫描单个商品并生成预警（定时全量扫描与「损耗登记后立即复查」共用）。
     *
     * @return [新增低库存数, 新增临期数]
     */
    public int[] scanProduct(Long productId) {
        Product p = productMapper.selectById(productId);
        if (p == null) {
            return new int[] {0, 0};
        }
        return scanProduct(p);
    }

    private int[] scanProduct(Product p) {
        LocalDate today = LocalDate.now();
        LocalDate expiringLimit = today.plusDays(expiringDays);
        int lowCreated = 0;
        int expiringCreated = 0;
        int stock = p.getStock() == null ? 0 : p.getStock();

        // 1. 低库存预警
        int threshold = p.getAlertThreshold() == null || p.getAlertThreshold() < 1
                ? 10 : p.getAlertThreshold();
        if (stock <= threshold && !hasPending(p.getId(), "LOW_STOCK")) {
            StockAlert alert = new StockAlert();
            alert.setProductId(p.getId());
            alert.setAlertType("LOW_STOCK");
            alert.setAlertThreshold(threshold);
            alert.setCurrentStock(stock);
            alert.setStatus("PENDING");
            stockAlertMapper.insert(alert);
            lowCreated++;
            log.info("生成低库存预警: productId={}, stock={}, threshold={}", p.getId(), stock, threshold);
        }

        // 2. 临期预警（未过期且临近到期）
        LocalDate expiry = p.getExpiryDate();
        if (expiry != null && !expiry.isBefore(today) && !expiry.isAfter(expiringLimit)
                && !hasPending(p.getId(), "EXPIRING")) {
            long daysLeft = ChronoUnit.DAYS.between(today, expiry);
            StockAlert alert = new StockAlert();
            alert.setProductId(p.getId());
            alert.setAlertType("EXPIRING");
            alert.setAlertThreshold(0);
            alert.setCurrentStock(stock);
            alert.setRemark(daysLeft <= 0 ? "今日到期" : "距到期 " + daysLeft + " 天");
            alert.setStatus("PENDING");
            stockAlertMapper.insert(alert);
            expiringCreated++;
            log.info("生成临期预警: productId={}, expiryDate={}, daysLeft={}", p.getId(), expiry, daysLeft);
        }
        return new int[] {lowCreated, expiringCreated};
    }

    /** 该商品是否已有待处理的同类预警（去重） */
    private boolean hasPending(Long productId, String alertType) {
        return stockAlertMapper.selectCount(new LambdaQueryWrapper<StockAlert>()
                .eq(StockAlert::getProductId, productId)
                .eq(StockAlert::getAlertType, alertType)
                .eq(StockAlert::getStatus, "PENDING")) > 0;
    }
}
