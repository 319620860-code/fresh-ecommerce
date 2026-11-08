package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.ScheduleZone;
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

    @Autowired
    private com.fresh.service.NotificationService notificationService;

    @Autowired
    private com.fresh.mapper.MerchantMapper merchantMapper;

    @Autowired
    private com.fresh.mapper.UserMapper userMapper;

    /** 临期预警提前天数（一级档） */
    @Value("${stock.alert.expiring-days:7}")
    private int expiringDays;

    /**
     * 紧急档（二级提醒）：到期日距今不超过该小时数时再提醒一次，并同时推给店长与总部。
     * 竞品口径是"到期前 48h 提醒一次、24h 再提醒一次"；商品到期日只精确到天，
     * 因此这里用「是否处于到期当天所在的 N 小时窗口」判定，与镜像 ops.js 的
     * 距当日 23:59:59 剩余小时数同一算法。
     */
    @Value("${stock.alert.urgent-hours:24}")
    private int urgentHours;

    /** 扫描间隔（毫秒） */
    @Value("${stock.alert.scan-interval-ms:300000}")
    private long scanIntervalMs;

    @Scheduled(fixedDelayString = "${stock.alert.scan-interval-ms:300000}")
    @ScheduledLocked(key = "stock-scan", ttlSeconds = 240)
    public int[] scanStockAlerts() {
        return scanOnce();
    }

    /**
     * 不加分布式锁的一轮巡检：供管理端「立即巡检」手动触发用。
     * 与 SLA 扫描同一分工——锁只加在定时入口上，否则手动按钮会被定时任务的锁挡掉。
     */
    public int[] scanOnce() {
        List<Product> products = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getStatus, 1));
        int lowCreated = 0;
        int expiringCreated = 0;
        int urgentCreated = 0;
        for (Product p : products) {
            try {
                int[] created = scanProduct(p);
                lowCreated += created[0];
                expiringCreated += created[1];
                urgentCreated += created.length > 2 ? created[2] : 0;
            } catch (Exception e) {
                // 单个商品异常不中断整轮，下一轮会重新扫描
                log.warn("库存预警扫描单商品失败，跳过: productId={}, cause={}", p.getId(), e.getMessage());
            }
        }
        if (lowCreated > 0 || expiringCreated > 0 || urgentCreated > 0) {
            log.info("库存预警扫描完成: 新增低库存 {} 条, 临期 {} 条, 紧急临期 {} 条",
                    lowCreated, expiringCreated, urgentCreated);
        }
        return new int[] {lowCreated, expiringCreated, urgentCreated};
    }

    /**
     * 扫描单个商品并生成预警（定时全量扫描与「损耗登记后立即复查」共用）。
     *
     * @return [新增低库存数, 新增临期数, 新增紧急临期数]
     */
    public int[] scanProduct(Long productId) {
        Product p = productMapper.selectById(productId);
        if (p == null) {
            return new int[] {0, 0, 0};
        }
        return scanProduct(p);
    }

    private int[] scanProduct(Product p) {
        LocalDate today = ScheduleZone.today();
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
        // 3. 紧急档：到期当天（距当日结束不足 24h）再升级提醒一次，并推给店长与总部。
        //    只有一档时"今天到期"和"还有 6 天到期"在列表里看起来一样急，运营无从取舍。
        int urgentCreated = 0;
        if (expiry != null && expiry.isEqual(today) && urgentHours > 0
                && !hasPending(p.getId(), "EXPIRING_URGENT")) {
            StockAlert urgent = new StockAlert();
            urgent.setProductId(p.getId());
            urgent.setAlertType("EXPIRING_URGENT");
            urgent.setAlertThreshold(0);
            urgent.setCurrentStock(stock);
            urgent.setRemark("距到期不足 " + urgentHours + " 小时，请尽快折扣清仓或下架");
            urgent.setStatus("PENDING");
            stockAlertMapper.insert(urgent);
            urgentCreated++;
            notifyUrgent(p, stock);
            log.info("生成紧急临期预警: productId={}, expiryDate={}, stock={}", p.getId(), expiry, stock);
        }
        return new int[] {lowCreated, expiringCreated, urgentCreated};
    }

    /** 紧急档推送：店长站内信 + 平台管理员站内信；通知失败不影响预警生成 */
    private void notifyUrgent(Product p, int stock) {
        try {
            com.fresh.entity.Merchant m = p.getMerchantId() == null ? null
                    : merchantMapper.selectById(p.getMerchantId());
            if (m != null && m.getUserId() != null) {
                notificationService.create(m.getUserId(), "STOCK", "商品即将到期（最后提醒）",
                        "「" + p.getName() + "」距到期不足 " + urgentHours + " 小时，当前库存 " + stock
                                + " 件。请在「库存预警」页选择折扣清仓或报损下架，逾期将由系统按过期报废处理。",
                        "STOCK_URGENT:" + p.getId(), "/merchant/stock-alerts");
            }
            for (com.fresh.entity.User admin : userMapper.selectList(
                    new LambdaQueryWrapper<com.fresh.entity.User>().eq(com.fresh.entity.User::getRole, "ADMIN"))) {
                notificationService.create(admin.getId(), "STOCK", "平台提醒：有商品进入到期最后窗口",
                        "「" + p.getName() + "」距到期不足 " + urgentHours + " 小时（商家 "
                                + (m == null ? p.getMerchantId() : m.getShopName()) + "），逾期将计入该商家损耗。",
                        "STOCK_URGENT_ADMIN:" + p.getId() + ":" + admin.getId(), "/admin/stock-alerts");
            }
        } catch (Exception e) {
            log.warn("紧急临期推送失败（不影响预警）: productId={}, err={}", p.getId(), e.getMessage());
        }
    }

    /** 该商品是否已有待处理的同类预警（去重） */
    private boolean hasPending(Long productId, String alertType) {
        return stockAlertMapper.selectCount(new LambdaQueryWrapper<StockAlert>()
                .eq(StockAlert::getProductId, productId)
                .eq(StockAlert::getAlertType, alertType)
                .eq(StockAlert::getStatus, "PENDING")) > 0;
    }
}
