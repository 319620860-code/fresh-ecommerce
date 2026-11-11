package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.ExpiryWindow;
import com.fresh.dto.OperatingMetricsVO;
import com.fresh.entity.Order;
import com.fresh.entity.Product;
import com.fresh.entity.ProductBatch;
import com.fresh.entity.StockLog;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductBatchMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.StockLogMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 经营指标统一口径组件。
 *
 * <p>管理端传 {@code merchantId = null} 取全平台；商家端传服务端解析出的商家 id。
 * 两边使用同一套算法，避免两处实现对不上。</p>
 */
@Service
public class OperatingMetricsService {

    /** 损耗流水：过期报废 + 人工损耗；SCRAP 兼容历史数据 */
    private static final List<String> LOSS_TYPES = List.of("EXPIRE", "DAMAGE", "SCRAP");

    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private com.fresh.service.impl.RefundService refundService;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private ProductBatchMapper batchMapper;
    @Autowired
    private StockLogMapper stockLogMapper;

    /**
     * @param merchantId 商家 id；null 表示全平台（管理端）
     * @param bizDay     业务日（统一用 ScheduleZone.today()）
     * @param windowDays 损耗/呆滞观察窗口，默认 30 天
     */
    public OperatingMetricsVO compute(Long merchantId, LocalDate bizDay, int windowDays) {
        OperatingMetricsVO m = new OperatingMetricsVO();

        // ---------- 订单：今日支付订单净额（按支付日归属，出金 = 退款 + 赔付） ----------
        List<Order> orders = orderMapper.selectList(orderScope(merchantId));
        List<Order> todayPaid = orders.stream()
                .filter(o -> o.getPayTime() != null && o.getPayAmount() != null
                        && o.getPayTime().toLocalDate().equals(bizDay))
                .toList();
        Map<Long, BigDecimal> outflowByOrder = refundService.outflowByOrderId(todayPaid);
        BigDecimal todayNet = BigDecimal.ZERO;
        long pendingShipment = 0;
        for (Order o : orders) {
            if ("PAID".equals(o.getStatus())) {
                pendingShipment++;
            }
        }
        // 今日支付过的订单都计入（含之后整单退款/取消的），净额扣减截至当前的累计出金，
        // 与管理端 overview 共用同一口径；不再单独按订单支付日去扫 COMP 流水（跨日赔付会漏）。
        for (Order o : todayPaid) {
            todayNet = todayNet.add(o.getPayAmount())
                    .subtract(outflowByOrder.getOrDefault(o.getId(), BigDecimal.ZERO));
        }
        long todayPaidOrders = todayPaid.size();
        m.setTodayPaidOrders(todayPaidOrders);
        m.setTodayNetSales(todayNet.setScale(2, RoundingMode.HALF_UP));
        m.setTodayAvgOrderValue(todayPaidOrders == 0 ? null
                : todayNet.divide(BigDecimal.valueOf(todayPaidOrders), 2, RoundingMode.HALF_UP));
        m.setPendingShipment(pendingShipment);

        // ---------- 临期货值（D-3 可售批次 × 采购单价） ----------
        List<Product> products = productMapper.selectList(productScope(merchantId));
        Map<Long, BigDecimal> costById = products.stream()
                .collect(Collectors.toMap(Product::getId,
                        p -> p.getCostPrice() == null ? BigDecimal.ZERO : p.getCostPrice(), (a, b) -> a));
        BigDecimal nearExpiryValue = BigDecimal.ZERO;
        List<ProductBatch> sellableBatches = batchMapper.selectList(
                new LambdaQueryWrapper<ProductBatch>()
                        .eq(merchantId != null, ProductBatch::getMerchantId, merchantId)
                        .eq(ProductBatch::getStatus, 1)
                        .gt(ProductBatch::getAvailableQty, 0));
        for (ProductBatch b : sellableBatches) {
            if (!ExpiryWindow.isNearExpiry(b.getExpiresAt(), bizDay)) {
                continue;
            }
            BigDecimal unitCost = b.getUnitCost() != null ? b.getUnitCost()
                    : costById.getOrDefault(b.getProductId(), BigDecimal.ZERO);
            nearExpiryValue = nearExpiryValue.add(unitCost.multiply(BigDecimal.valueOf(b.getAvailableQty())));
        }
        m.setNearExpiryValue(nearExpiryValue.setScale(2, RoundingMode.HALF_UP));

        // ---------- 损耗率（近 N 天成本口径） ----------
        LocalDateTime since = bizDay.minusDays(windowDays).atStartOfDay();
        List<StockLog> recentLogs = stockLogMapper.selectList(
                new LambdaQueryWrapper<StockLog>()
                        .eq(merchantId != null, StockLog::getMerchantId, merchantId)
                        .in(StockLog::getBizType, List.of("EXPIRE", "DAMAGE", "SCRAP", "PURCHASE_IN", "ORDER_RESERVE"))
                        .ge(StockLog::getCreatedAt, since));
        BigDecimal lossAmount = BigDecimal.ZERO;
        BigDecimal purchaseAmount = BigDecimal.ZERO;
        Set<Long> soldProductIds = new HashSet<>();
        for (StockLog log : recentLogs) {
            String bizType = log.getBizType();
            if ("ORDER_RESERVE".equals(bizType)) {
                if (log.getChangeQty() != null && log.getChangeQty() < 0 && log.getProductId() != null) {
                    soldProductIds.add(log.getProductId());
                }
                continue;
            }
            if (log.getChangeQty() == null || log.getProductId() == null) {
                continue;
            }
            BigDecimal amount = costById.getOrDefault(log.getProductId(), BigDecimal.ZERO)
                    .multiply(BigDecimal.valueOf(Math.abs(log.getChangeQty())));
            if ("PURCHASE_IN".equals(bizType)) {
                purchaseAmount = purchaseAmount.add(amount);
            } else if (LOSS_TYPES.contains(bizType)) {
                lossAmount = lossAmount.add(amount);
            }
        }
        m.setLossAmount(lossAmount.setScale(2, RoundingMode.HALF_UP));
        m.setPurchaseAmount(purchaseAmount.setScale(2, RoundingMode.HALF_UP));
        m.setLossRate(purchaseAmount.signum() == 0 ? null
                : lossAmount.multiply(BigDecimal.valueOf(100)).divide(purchaseAmount, 2, RoundingMode.HALF_UP));

        // ---------- 呆滞库存（库存 > 0 且近 N 天无销售出库） ----------
        long slowMovingSkuCount = 0;
        BigDecimal slowMovingStockValue = BigDecimal.ZERO;
        for (Product p : products) {
            int stock = p.getStock() == null ? 0 : p.getStock();
            if (stock <= 0 || soldProductIds.contains(p.getId())) {
                continue;
            }
            slowMovingSkuCount++;
            slowMovingStockValue = slowMovingStockValue
                    .add(costById.getOrDefault(p.getId(), BigDecimal.ZERO).multiply(BigDecimal.valueOf(stock)));
        }
        m.setSlowMovingSkuCount(slowMovingSkuCount);
        m.setSlowMovingStockValue(slowMovingStockValue.setScale(2, RoundingMode.HALF_UP));
        return m;
    }

    private LambdaQueryWrapper<Order> orderScope(Long merchantId) {
        LambdaQueryWrapper<Order> w = new LambdaQueryWrapper<>();
        if (merchantId != null) {
            w.eq(Order::getMerchantId, merchantId);
        }
        return w;
    }

    private LambdaQueryWrapper<Product> productScope(Long merchantId) {
        LambdaQueryWrapper<Product> w = new LambdaQueryWrapper<>();
        if (merchantId != null) {
            w.eq(Product::getMerchantId, merchantId);
        }
        return w;
    }
}
