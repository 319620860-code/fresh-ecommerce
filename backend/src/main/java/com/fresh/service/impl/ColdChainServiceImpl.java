package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.common.ScheduledLocked;
import com.fresh.dto.ColdChainIssueVO;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.entity.TemperatureRecord;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.TemperatureRecordMapper;
import com.fresh.service.ColdChainService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 冷链温控实现（论文「不足与展望」4.3）。
 *
 * <p>核心能力：</p>
 * <ul>
 *   <li><b>多温区主数据</b>：商品 {@code tempZone}（COLD 0~4℃ / FROZEN ≤-18℃ / NORMAL 常温 / AMBIENT），
 *       与 {@code freshnessLevel} 共同刻画仓储温区；</li>
 *   <li><b>IoT 全程温控</b>：{@link #mockSample()} 周期性生成模拟探针采样写入
 *       {@code temperature_record}，供全程温度追溯；</li>
 *   <li><b>超温拦截</b>：{@link #assertShippable} 在发货/出库前校验冷链商品的实时温度是否落在所属温区，
 *       超标则禁止发货，从源头杜绝「脱冷商品入市」。</li>
 * </ul>
 * <p>毕设环境不接真实温枪/网关，采样由 {@link #mockSample()} 模拟；真实接入只需替换数据源即可。</p>
 */
@Service
public class ColdChainServiceImpl implements ColdChainService {

    private static final Logger log = LoggerFactory.getLogger(ColdChainServiceImpl.class);

    /** 各温区合规区间 [min, max]（℃）（MQTT 桥接等跨包复用） */
    public static final Map<String, double[]> ZONE_BOUNDS = Map.of(
            "COLD", new double[]{0, 4},
            "FROZEN", new double[]{-22, -15},
            "NORMAL", new double[]{0, 25},
            "AMBIENT", new double[]{0, 30}
    );

    /** 各温区模拟采样中心值 */
    private static final Map<String, Double> ZONE_CENTER = Map.of(
            "COLD", 2.0,
            "FROZEN", -18.0,
            "NORMAL", 18.0,
            "AMBIENT", 22.0
    );

    @Autowired
    private TemperatureRecordMapper tempMapper;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private OrderItemMapper orderItemMapper;

    private final Random rnd = new Random(20261017L);

    @Override
    public void assertShippable(Long orderId, List<Long> productIds) {
        // 订单绑定记录优先：带单上报的探针更能反映本单承运温控；无绑定记录时回退商品级采样
        List<TemperatureRecord> bound = orderId == null ? List.of() : recentByOrder(orderId, 30);
        for (Long pid : productIds) {
            Product p = productMapper.selectById(pid);
            if (p == null || !Integer.valueOf(1).equals(p.getColdChainRequired())) {
                continue; // 仅校验冷链商品
            }
            String zone = resolveZone(p);
            double[] bounds = ZONE_BOUNDS.get(zone);
            if (bounds == null) {
                continue;
            }
            // 取最近 3 条采样：任一超温即拦截。
            // 只查最新一条时，一次偶发超温会被后续正常采样瞬间"洗白"，拦截形同虚设。
            List<TemperatureRecord> recent = bound.stream()
                    .filter(r -> pid.equals(r.getProductId()))
                    .limit(3)
                    .toList();
            if (recent.isEmpty()) {
                recent = tempMapper.selectList(new LambdaQueryWrapper<TemperatureRecord>()
                        .eq(TemperatureRecord::getProductId, pid)
                        .orderByDesc(TemperatureRecord::getRecordedAt)
                        .last("limit 3"));
            }
            if (recent.isEmpty()) {
                continue; // 无记录视为合规（探针尚未采样）
            }
            for (TemperatureRecord last : recent) {
                double t = last.getTemp() == null ? 0 : last.getTemp().doubleValue();
                if (t < bounds[0] || t > bounds[1]) {
                    throw new BizException("冷链超温拦截：商品「" + p.getName() + "」温区 " + zone
                            + " 合规区间 " + bounds[0] + "~" + bounds[1] + "℃，实测 " + t
                            + "℃（记录时间 " + last.getRecordedAt() + "），已禁止发货，请核查冷链设备。");
                }
            }
        }
    }

    @Override
    public void assertStorable(Long productId) {
        if (productId == null) {
            return;
        }
        Product p = productMapper.selectById(productId);
        if (p == null || !Integer.valueOf(1).equals(p.getColdChainRequired())) {
            return; // 仅校验冷链商品
        }
        String zone = resolveZone(p);
        double[] bounds = ZONE_BOUNDS.get(zone);
        if (bounds == null) {
            return;
        }
        // 与发货拦截同口径：近 3 条采样任一超温即拦截，防偶发超温被后续正常采样"洗白"
        List<TemperatureRecord> recent = tempMapper.selectList(new LambdaQueryWrapper<TemperatureRecord>()
                .eq(TemperatureRecord::getProductId, productId)
                .orderByDesc(TemperatureRecord::getRecordedAt)
                .last("limit 3"));
        for (TemperatureRecord last : recent) {
            double t = last.getTemp() == null ? 0 : last.getTemp().doubleValue();
            if (t < bounds[0] || t > bounds[1]) {
                throw new BizException("冷链超温拦截：商品「" + p.getName() + "」温区 " + zone
                        + " 合规区间 " + bounds[0] + "~" + bounds[1] + "℃，实测 " + t
                        + "℃（记录时间 " + last.getRecordedAt() + "），已禁止入库，请先处理温控告警。");
            }
        }
    }

    @Override
    public ColdChainIssueVO findBreach(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return null;
        }
        for (Long pid : productIds) {
            Product p = productMapper.selectById(pid);
            if (p == null || !Integer.valueOf(1).equals(p.getColdChainRequired())) {
                continue;
            }
            String zone = resolveZone(p);
            double[] bounds = ZONE_BOUNDS.get(zone);
            if (bounds == null) {
                continue;
            }
            List<TemperatureRecord> recent = tempMapper.selectList(new LambdaQueryWrapper<TemperatureRecord>()
                    .eq(TemperatureRecord::getProductId, pid)
                    .orderByDesc(TemperatureRecord::getRecordedAt)
                    .last("limit 3"));
            for (TemperatureRecord r : recent) {
                double t = r.getTemp() == null ? 0 : r.getTemp().doubleValue();
                if ("WARN".equals(r.getStatus()) || t < bounds[0] || t > bounds[1]) {
                    ColdChainIssueVO vo = new ColdChainIssueVO();
                    vo.setProductId(p.getId());
                    vo.setProductName(p.getName());
                    vo.setProductImage(p.getMainImage());
                    vo.setZone(zone);
                    vo.setTemp(r.getTemp());
                    vo.setZoneMin(bounds[0]);
                    vo.setZoneMax(bounds[1]);
                    vo.setRecordedAt(r.getRecordedAt());
                    return vo;
                }
            }
        }
        return null;
    }

    @Override
    public List<TemperatureRecord> recent(Long productId, int limit) {
        int n = Math.min(Math.max(limit, 1), 50);
        return tempMapper.selectList(new LambdaQueryWrapper<TemperatureRecord>()
                .eq(TemperatureRecord::getProductId, productId)
                .orderByDesc(TemperatureRecord::getRecordedAt)
                .last("limit " + n));
    }

    @Override
    public List<TemperatureRecord> recentByOrder(Long orderId, int limit) {
        if (orderId == null) {
            return List.of();
        }
        int n = Math.min(Math.max(limit, 1), 100);
        return tempMapper.selectList(new LambdaQueryWrapper<TemperatureRecord>()
                .eq(TemperatureRecord::getOrderId, orderId)
                .orderByDesc(TemperatureRecord::getRecordedAt)
                .last("limit " + n));
    }

    /**
     * 模拟 IoT 探针采样：对全部冷链商品各写一条落在温区内的温度记录（含微小波动）；
     * 对配送中的冷链订单额外写入「订单+运单」绑定的在途采样，供订单详情全程追溯。
     * 每 5 分钟触发一次（配置 cold-chain.iot-interval-ms），管理端也可手动触发一轮。
     *
     * @return 本轮实际写入的采样条数
     */
    @Override
    @Scheduled(fixedDelayString = "${cold-chain.iot-interval-ms:300000}")
    @ScheduledLocked(key = "cold-chain-sample", ttlSeconds = 240)
    public int mockSample() {
        int written = 0;
        try {
            LocalDateTime now = LocalDateTime.now();
            List<Product> products = productMapper.selectList(new LambdaQueryWrapper<Product>()
                    .eq(Product::getColdChainRequired, 1));
            for (Product p : products) {
                if (writeSample(p, now, null, null)) {
                    written++;
                }
            }
            written += sampleInTransit(now);
        } catch (Exception e) {
            log.warn("模拟 IoT 温度采样失败（不影响主流程）", e);
        }
        return written;
    }

    /** 在途冷链订单采样：按订单+运单绑定落库，补齐「仓储 → 承运」全程温度链 */
    private int sampleInTransit(LocalDateTime now) {
        List<Order> orders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getStatus, "SHIPPED")
                .eq(Order::getDeliveryType, "COLD_CHAIN")
                .isNotNull(Order::getShipTime)
                .orderByDesc(Order::getShipTime)
                .last("limit 50"));
        int written = 0;
        for (Order order : orders) {
            String waybillNo = order.getWaybillNo() == null || order.getWaybillNo().isBlank()
                    ? "CC" + order.getOrderNo() : order.getWaybillNo();
            List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                    .eq(OrderItem::getOrderId, order.getId()));
            for (OrderItem item : items) {
                Product p = productMapper.selectById(item.getProductId());
                if (p == null || !Integer.valueOf(1).equals(p.getColdChainRequired())) {
                    continue;
                }
                if (writeSample(p, now, order.getId(), waybillNo)) {
                    written++;
                }
            }
        }
        return written;
    }

    private boolean writeSample(Product p, LocalDateTime now, Long orderId, String waybillNo) {
        String zone = resolveZone(p);
        double[] bounds = ZONE_BOUNDS.get(zone);
        if (bounds == null) {
            return false;
        }
        double center = ZONE_CENTER.getOrDefault(zone, (bounds[0] + bounds[1]) / 2.0);
        double noise = (rnd.nextDouble() - 0.5) * (bounds[1] - bounds[0]) * 0.3;
        double t = center + noise;
        TemperatureRecord rec = new TemperatureRecord();
        rec.setProductId(p.getId());
        rec.setMerchantId(p.getMerchantId());
        rec.setOrderId(orderId);
        rec.setWaybillNo(waybillNo);
        rec.setZone(zone);
        rec.setTemp(BigDecimal.valueOf(Math.round(t * 10.0) / 10.0));
        rec.setSource("IOT_MOCK");
        rec.setStatus("OK");
        rec.setRecordedAt(now);
        tempMapper.insert(rec);
        return true;
    }

    /** 演示用：注入一次超温记录，使该商品下次发货被拦截 */
    @Override
    public void injectBreach(Long productId) {
        Product p = productMapper.selectById(productId);
        if (p == null) {
            throw new BizException("商品不存在");
        }
        if (!Integer.valueOf(1).equals(p.getColdChainRequired())) {
            throw new BizException("该商品非冷链商品，无需温控拦截演示");
        }
        String zone = resolveZone(p);
        double[] bounds = ZONE_BOUNDS.get(zone);
        if (bounds == null) {
            throw new BizException("温区未知，无法演示超温");
        }
        // 注入一个明显越上限的温度
        double breach = bounds[1] + 5.0;
        TemperatureRecord rec = new TemperatureRecord();
        rec.setProductId(p.getId());
        rec.setMerchantId(p.getMerchantId());
        rec.setZone(zone);
        rec.setTemp(BigDecimal.valueOf(breach));
        rec.setSource("MANUAL");
        rec.setStatus("WARN");
        rec.setRecordedAt(LocalDateTime.now());
        tempMapper.insert(rec);
    }

    @Override
    public TemperatureRecord report(Long orderId, Long productId, java.math.BigDecimal temp, String waybillNo) {
        Product p = productMapper.selectById(productId);
        if (p == null) {
            throw new BizException("商品不存在");
        }
        if (!Integer.valueOf(1).equals(p.getColdChainRequired())) {
            throw new BizException("该商品非冷链商品，无需温度上报");
        }
        if (temp == null || temp.doubleValue() < -60 || temp.doubleValue() > 80) {
            throw new BizException("温度值超出可上报范围（-60~80℃）");
        }
        String zone = resolveZone(p);
        double[] bounds = ZONE_BOUNDS.get(zone);
        double v = temp.doubleValue();
        boolean breach = bounds != null && (v > bounds[1] || v < bounds[0]);
        TemperatureRecord rec = new TemperatureRecord();
        rec.setProductId(p.getId());
        rec.setMerchantId(p.getMerchantId());
        rec.setOrderId(orderId);
        rec.setWaybillNo(waybillNo);
        rec.setZone(zone);
        rec.setTemp(java.math.BigDecimal.valueOf(Math.round(v * 10) / 10.0));
        rec.setSource("REPORT");
        rec.setStatus(breach ? "WARN" : "OK");
        rec.setRecordedAt(LocalDateTime.now());
        tempMapper.insert(rec);
        return rec;
    }

    /**
     * 由商品温区或新鲜度推导温区（供 MQTT 桥接等复用）。
     *
     * <p>冷链商品（coldChainRequired=1）未显式配置温区时，默认按 COLD（0~4℃）校验——
     * 早期实现回落 NORMAL（0~25℃），导致需冷藏的商品用常温区间把关，20℃ 也判"合规"，
     * 超温拦截对这类商品完全失效。</p>
     */
    public static String resolveZone(Product p) {
        if (p.getTempZone() != null && !p.getTempZone().isBlank()) {
            return p.getTempZone().toUpperCase();
        }
        if ("FROZEN".equals(p.getFreshnessLevel())) {
            return "FROZEN";
        }
        if ("COLD".equals(p.getFreshnessLevel())) {
            return "COLD";
        }
        if (Integer.valueOf(1).equals(p.getColdChainRequired())) {
            return "COLD"; // 冷链商品默认冷藏温区，杜绝"常温区间冒充合规"
        }
        return "NORMAL";
    }

    /** 供其他服务查询温区中文名 */
    public static String zoneLabel(String zone) {
        return switch (zone) {
            case "COLD" -> "冷藏 0~4℃";
            case "FROZEN" -> "冷冻 ≤-18℃";
            case "AMBIENT" -> "常温";
            default -> "常温";
        };
    }

    public static List<String> zoneOptions() {
        return new ArrayList<>(ZONE_BOUNDS.keySet());
    }
}
