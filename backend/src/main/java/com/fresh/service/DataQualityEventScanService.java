package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fresh.algorithm.PriceGuardRules;
import com.fresh.algorithm.StoreDataQualityRules;
import com.fresh.entity.Product;
import com.fresh.entity.SeckillActivity;
import com.fresh.entity.StoreDataCheck;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SeckillActivityMapper;
import com.fresh.mapper.StoreDataCheckMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 数据质量事件采集：从 5 条规则的既有落点做只读扫描，统一转成事件。
 *
 * <p>本类不改任何业务模块的写入逻辑，只读它们已经产出的数据：</p>
 * <ul>
 *   <li>STORE 三条（COORD_SWAPPED / HOURS_EMPTY / RADIUS_MISSING）← {@code store_data_check} OPEN 记录（S1 门店闸门产出）；</li>
 *   <li>PRICE（PRICE_BELOW_COST）← {@code product.price < product.cost_price}；</li>
 *   <li>STOCK（SECKILL_STOCK_DIFF）← {@code seckill_activity.seckill_stock > product.stock}。</li>
 * </ul>
 * 单个来源失败（如表尚未迁移）只记日志，不影响其他来源。
 */
@Service
public class DataQualityEventScanService {

    private static final Logger log = LoggerFactory.getLogger(DataQualityEventScanService.class);

    /** 门店闸门纳入事件中心的三条规则 */
    private static final Set<String> STORE_RULES = Set.of(
            StoreDataQualityRules.COORD_SWAPPED,
            StoreDataQualityRules.HOURS_EMPTY,
            StoreDataQualityRules.RADIUS_MISSING);

    public static final String SECKILL_STOCK_DIFF = "SECKILL_STOCK_DIFF";

    @Autowired
    private DataQualityEventService eventService;

    @Autowired
    private StoreDataCheckMapper storeDataCheckMapper;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private SeckillActivityMapper seckillActivityMapper;

    /**
     * 扫描全部来源并写入事件中心。
     *
     * @return 各来源「本次新增事件条数」与合计 created（重复事件不计入）
     */
    public Map<String, Integer> scanAll() {
        int store = safeScan("store", this::scanStore);
        int price = safeScan("price", this::scanPrice);
        int seckill = safeScan("seckill", this::scanSeckill);
        Map<String, Integer> result = new LinkedHashMap<>();
        result.put("store", store);
        result.put("price", price);
        result.put("seckill", seckill);
        result.put("created", store + price + seckill);
        log.info("数据质量事件扫描完成: 门店 {} 条, 价格 {} 条, 秒杀库存 {} 条, 新增合计 {} 条",
                store, price, seckill, store + price + seckill);
        return result;
    }

    private int scanStore() {
        List<StoreDataCheck> checks = storeDataCheckMapper.selectList(
                new LambdaQueryWrapper<StoreDataCheck>()
                        .eq(StoreDataCheck::getStatus, "OPEN")
                        .in(StoreDataCheck::getCheckCode, STORE_RULES));
        int created = 0;
        for (StoreDataCheck check : checks) {
            if (eventService.record("STORE", check.getCheckCode(), check.getSeverity(),
                    "merchant:" + check.getMerchantId(), check.getDetail())) {
                created++;
            }
        }
        return created;
    }

    private int scanPrice() {
        QueryWrapper<Product> wrapper = new QueryWrapper<>();
        wrapper.select("id", "merchant_id", "name", "price", "cost_price")
                .apply("cost_price IS NOT NULL AND cost_price > 0 AND price < cost_price");
        List<Product> products = productMapper.selectList(wrapper);
        int created = 0;
        for (Product product : products) {
            String detail = "商品「" + product.getName() + "」售价 ¥" + money(product.getPrice())
                    + " 低于成本 ¥" + money(product.getCostPrice())
                    + "（毛利率 " + marginPercent(product.getPrice(), product.getCostPrice()) + "%）";
            if (eventService.record("PRICE", PriceGuardRules.PRICE_BELOW_COST, "BLOCK",
                    "product:" + product.getId(), detail)) {
                created++;
            }
        }
        return created;
    }

    private int scanSeckill() {
        List<SeckillActivity> activities = seckillActivityMapper.selectList(
                new LambdaQueryWrapper<SeckillActivity>()
                        .eq(SeckillActivity::getStatus, 1)
                        .gt(SeckillActivity::getEndTime, LocalDateTime.now()));
        Map<Long, Product> products = productsOf(activities);
        int created = 0;
        for (SeckillActivity activity : activities) {
            Product product = products.get(activity.getProductId());
            if (product == null) {
                continue;
            }
            int productStock = product.getStock() == null ? 0 : product.getStock();
            int seckillStock = activity.getSeckillStock() == null ? 0 : activity.getSeckillStock();
            if (seckillStock <= productStock) {
                continue;
            }
            String detail = "秒杀活动「" + activity.getTitle() + "」(id=" + activity.getId()
                    + ") 秒杀库存 " + seckillStock + " 超过商品可用库存 " + productStock
                    + "（商品 id=" + product.getId() + "）";
            if (eventService.record("STOCK", SECKILL_STOCK_DIFF, "WARN",
                    "seckill:" + activity.getId(), detail)) {
                created++;
            }
        }
        return created;
    }

    private Map<Long, Product> productsOf(List<SeckillActivity> activities) {
        List<Long> productIds = activities.stream()
                .map(SeckillActivity::getProductId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (productIds.isEmpty()) {
            return Map.of();
        }
        return productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
    }

    private int safeScan(String source, Supplier<Integer> action) {
        try {
            return action.get();
        } catch (Exception e) {
            // 表未迁移或来源暂不可用时跳过，不阻断其他来源
            log.warn("数据质量事件扫描来源 {} 失败，已跳过: {}", source, e.getMessage());
            return 0;
        }
    }

    private static String money(BigDecimal value) {
        return value == null ? "null" : value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String marginPercent(BigDecimal price, BigDecimal cost) {
        if (price == null || cost == null || cost.compareTo(BigDecimal.ZERO) <= 0) {
            return "N/A";
        }
        return price.subtract(cost)
                .divide(cost, 4, RoundingMode.HALF_UP)
                .multiply(new BigDecimal("100"))
                .setScale(2, RoundingMode.HALF_UP)
                .toPlainString();
    }
}
