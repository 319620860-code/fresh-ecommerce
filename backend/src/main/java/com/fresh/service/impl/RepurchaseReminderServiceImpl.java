package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.MemberLevelRule;
import com.fresh.entity.Category;
import com.fresh.entity.Notification;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.entity.User;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.NotificationMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.NotificationService;
import com.fresh.service.RepurchaseReminderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 主动复购/补货提醒实现（P0-2）。
 *
 * <p>复购统计口径与 {@code MemberServiceImpl.repurchaseCompare} 对齐（payTime 窗口、
 * 订单数-1 为复购次数），不自造第二套口径。行为数据仅作旁路，主数据来自订单表。</p>
 */
@Service
public class RepurchaseReminderServiceImpl implements RepurchaseReminderService {

    /** 复购提醒 bizNo 前缀（幂等键，勿改——与 PAID:/SHIPPED: 等同一套约定） */
    public static final String BIZ_PREFIX = "REPLENISH:";

    /**
     * SKU 级提醒的 bizNo：{@code REPLENISH:SKU:userId:productId:yyyy-MM-dd}。
     * 加 SKU 段是为了与 {@link #scan()} 的品类级键隔离——两套键都含数字 id，
     * 品类 id 与商品 id 数值相同且同日到期时会误判为已推送。
     */
    private static final String SKU_BIZ_PREFIX = BIZ_PREFIX + "SKU:";

    private static final long DAY_MS = 86400000L;

    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private CategoryMapper categoryMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private NotificationService notificationService;
    @Autowired
    private NotificationMapper notificationMapper;

    /** 补货间隔（天）：高频生鲜品类默认周补节奏 */
    @Value("${repurchase.reminder.min-gap-days:7}")
    private int minGapDays;

    /** 回购衰减上限（天）：超过则视为已流失，不再打扰 */
    @Value("${repurchase.reminder.max-gap-days:60}")
    private int maxGapDays;

    /** 单轮触达用户上限（演示库保护，防全表推送） */
    @Value("${repurchase.reminder.max-users:200}")
    private int maxUsers;

    @Override
    @Transactional
    public int scan() {
        LocalDateTime now = LocalDateTime.now();
        // 近 90 天有支付订单的记录（复购口径与 repurchaseCompare 一致：payTime 窗口）
        List<Order> orders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .isNotNull(Order::getPayTime)
                .in(Order::getStatus, "PAID", "SHIPPED", "DELIVERED", "COMPLETED")
                .ge(Order::getPayTime, now.minusDays(90))
                .orderByDesc(Order::getPayTime)
                .last("limit 5000"));
        if (orders.isEmpty()) {
            return 0;
        }
        // 明细 → 商品 → 品类，一次性批量取（避免逐单 N+1）
        List<Long> orderIds = orders.stream().map(Order::getId).toList();
        Map<Long, List<OrderItem>> itemsByOrder = new HashMap<>();
        for (OrderItem oi : orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .in(OrderItem::getOrderId, orderIds))) {
            itemsByOrder.computeIfAbsent(oi.getOrderId(), k -> new ArrayList<>()).add(oi);
        }
        List<Long> productIds = itemsByOrder.values().stream().flatMap(List::stream)
                .map(OrderItem::getProductId).filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, Product> productMap = productIds.isEmpty() ? Map.of()
                : productMapper.selectBatchIds(productIds).stream()
                        .collect(java.util.stream.Collectors.toMap(Product::getId, p -> p, (a, b) -> a));

        // userId -> (categoryId -> long[0]=购买次数, long[1]=最近一次 payTime epochMilli)
        Map<Long, Map<Long, long[]>> byUser = new LinkedHashMap<>();
        Map<Long, BigDecimal> savedByUser = new HashMap<>();
        for (Order o : orders) {
            List<OrderItem> items = itemsByOrder.get(o.getId());
            if (items == null || items.isEmpty()) {
                continue;
            }
            savedByUser.merge(o.getUserId(), nvl(o.getMemberDiscount()).add(nvl(o.getCouponDiscount()))
                    .add(nvl(o.getPointsDiscount())), BigDecimal::add);
            for (OrderItem oi : items) {
                Product p = productMap.get(oi.getProductId());
                if (p == null || p.getCategoryId() == null) {
                    continue;
                }
                long[] agg = byUser.computeIfAbsent(o.getUserId(), k -> new LinkedHashMap<>())
                        .computeIfAbsent(p.getCategoryId(), k -> new long[2]);
                agg[0] += Math.max(1, oi.getQuantity() == null ? 1 : oi.getQuantity());
                agg[1] = Math.max(agg[1], o.getPayTime().atZone(java.time.ZoneId.systemDefault())
                        .toInstant().toEpochMilli());
            }
        }

        int touched = 0;
        LocalDate today = now.toLocalDate();
        for (Map.Entry<Long, Map<Long, long[]>> e : byUser.entrySet()) {
            if (touched >= maxUsers) {
                break;
            }
            Long userId = e.getKey();
            // 找「买得最多且已到补货间隔」的品类
            Map.Entry<Long, long[]> best = null;
            for (Map.Entry<Long, long[]> ce : e.getValue().entrySet()) {
                if (best == null || ce.getValue()[0] > best.getValue()[0]) {
                    best = ce;
                }
            }
            if (best == null) {
                continue;
            }
            long days = (System.currentTimeMillis() - best.getValue()[1]) / 86400000L;
            if (days < minGapDays || days > maxGapDays) {
                continue; // 未到补货节奏，或已流失过久不再打扰
            }
            User u = userMapper.selectById(userId);
            if (u == null) {
                continue;
            }
            Category cat = categoryMapper.selectById(best.getKey());
            String catName = cat == null ? "常买好物" : cat.getName();
            // 会员身份按「生效等级」判：卡密激活的付费会员成长值可能还在普通档，用成长值会漏认
            long effectiveLevel = MemberLevelRule.effectiveLevelId(u);
            boolean paidMember = effectiveLevel > 1;
            StringBuilder content = new StringBuilder();
            content.append("你常买的「").append(catName).append("」已经 ").append(days)
                    .append(" 天没有回购了（近 90 天买过 ").append(best.getValue()[0]).append(" 件），");
            if (paidMember) {
                content.append("会员近 90 天累计已省 ¥").append(savedByUser.getOrDefault(userId, BigDecimal.ZERO)
                        .setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()).append("，");
            }
            content.append("点击补货，产地直发新鲜到家。");
            notificationService.create(userId, "REPURCHASE",
                    "该补货了 · " + catName,
                    content.toString(),
                    BIZ_PREFIX + userId + ":" + best.getKey() + ":" + today,
                    "/products?categoryId=" + best.getKey());
            touched++;
        }
        return touched;
    }

    @Override
    public List<Map<String, Object>> listForUser(Long userId) {
        if (userId == null) {
            return List.of();
        }
        List<Order> orders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .isNotNull(Order::getPayTime)
                .in(Order::getStatus, "PAID", "SHIPPED", "DELIVERED", "COMPLETED")
                .orderByDesc(Order::getPayTime)
                .last("limit 500"));
        if (orders.isEmpty()) {
            return List.of();
        }
        Map<Long, Order> orderById = new HashMap<>();
        for (Order o : orders) {
            orderById.put(o.getId(), o);
        }
        List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .in(OrderItem::getOrderId, orderById.keySet()));
        // productId -> 每次购买 [支付时间戳, 数量]
        Map<Long, List<long[]>> purchases = new LinkedHashMap<>();
        Map<Long, Integer> boughtTotal = new HashMap<>();
        for (OrderItem oi : items) {
            Order o = orderById.get(oi.getOrderId());
            if (o == null || oi.getProductId() == null) {
                continue;
            }
            int qty = oi.getQuantity() == null ? 1 : Math.max(1, oi.getQuantity());
            long payMs = o.getPayTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            purchases.computeIfAbsent(oi.getProductId(), k -> new ArrayList<>())
                    .add(new long[]{payMs, qty});
            boughtTotal.merge(oi.getProductId(), qty, Integer::sum);
        }
        if (purchases.isEmpty()) {
            return List.of();
        }
        Map<Long, Product> products = productMapper.selectBatchIds(purchases.keySet()).stream()
                .collect(Collectors.toMap(Product::getId, p -> p, (a, b) -> a));
        long now = System.currentTimeMillis();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<Long, List<long[]>> e : purchases.entrySet()) {
            Product p = products.get(e.getKey());
            if (p == null || p.getStatus() == null || p.getStatus() != 1) {
                continue;
            }
            List<long[]> list = new ArrayList<>(e.getValue());
            list.sort(Comparator.comparingLong(a -> a[0]));
            List<Double> gaps = new ArrayList<>();
            for (int i = 1; i < list.size(); i++) {
                double d = (list.get(i)[0] - list.get(i - 1)[0]) / (double) DAY_MS;
                if (d > 0.2) {
                    gaps.add(d);
                }
            }
            double cycleDays;
            String cycleSource;
            if (!gaps.isEmpty()) {
                cycleDays = round2(median(gaps));
                cycleSource = "HISTORY";
            } else {
                cycleDays = shelfLifeDays(p.getFreshnessLevel());
                cycleSource = "SHELF_LIFE";
            }
            long[] last = list.get(list.size() - 1);
            long dueMs = last[0] + Math.round(cycleDays * DAY_MS);
            int daysLeft = (int) Math.ceil((dueMs - now) / (double) DAY_MS);
            if (daysLeft > ADVANCE_DAYS) {
                continue;
            }
            List<Integer> recentQty = list.subList(Math.max(0, list.size() - 3), list.size()).stream()
                    .map(a -> (int) a[1]).toList();
            int suggestQty = Math.max(1, (int) Math.round(medianInt(recentQty)));

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("productId", p.getId());
            row.put("name", p.getName());
            row.put("subtitle", p.getSubtitle());
            row.put("mainImage", p.getMainImage());
            row.put("price", p.getPrice());
            row.put("unit", p.getUnit());
            row.put("stock", p.getStock());
            row.put("cycleDays", cycleDays == Math.rint(cycleDays) ? (Object) (long) cycleDays : (Object) cycleDays);
            row.put("cycleSource", cycleSource);
            row.put("buyTimes", list.size());
            row.put("boughtTotalQty", boughtTotal.getOrDefault(p.getId(), 0));
            row.put("lastBuyAt", Instant.ofEpochMilli(last[0]).atZone(ZoneId.systemDefault()).toLocalDate().toString());
            row.put("dueAt", Instant.ofEpochMilli(dueMs).atZone(ZoneId.systemDefault()).toLocalDate().toString());
            row.put("daysLeft", daysLeft);
            row.put("overdue", daysLeft <= 0);
            row.put("suggestQty", suggestQty);
            rows.add(row);
        }
        rows.sort(Comparator.<Map<String, Object>>comparingInt(r -> (int) r.get("daysLeft"))
                .thenComparing(r -> (int) r.get("buyTimes"), Comparator.reverseOrder()));
        return rows;
    }

    @Override
    @Transactional
    public int notifyForUser(Long userId) {
        List<Map<String, Object>> rows = listForUser(userId);
        int created = 0;
        for (Map<String, Object> r : rows) {
            String bizNo = SKU_BIZ_PREFIX + userId + ":" + r.get("productId") + ":" + r.get("dueAt");
            Long existed = notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                    .eq(Notification::getBizNo, bizNo));
            if (existed != null && existed > 0) {
                continue;
            }
            int suggestQty = (int) r.get("suggestQty");
            String unit = r.get("unit") == null ? "件" : String.valueOf(r.get("unit"));
            String content = "你上次购买「" + r.get("name") + "」是 " + r.get("lastBuyAt")
                    + "，按约 " + r.get("cycleDays") + " 天的购买节奏，现在该补货了"
                    + (suggestQty > 1 ? "（建议 " + suggestQty + " " + unit + "）" : "") + "。";
            notificationService.create(userId, "REPLENISH", "该补货了 · " + r.get("name"),
                    content, bizNo, "/product/" + r.get("productId"));
            created++;
        }
        return created;
    }

    private static double median(List<Double> nums) {
        if (nums.isEmpty()) {
            return 0;
        }
        List<Double> sorted = new ArrayList<>(nums);
        Collections.sort(sorted);
        int mid = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(mid) : (sorted.get(mid - 1) + sorted.get(mid)) / 2.0;
    }

    private static double medianInt(List<Integer> nums) {
        if (nums.isEmpty()) {
            return 0;
        }
        List<Integer> sorted = new ArrayList<>(nums);
        Collections.sort(sorted);
        int mid = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(mid) : (sorted.get(mid - 1) + sorted.get(mid)) / 2.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }

    /** 无复购历史时的默认消耗周期（天）：生鲜按保鲜难度递减，与镜像口径一致 */
    private static int shelfLifeDays(String level) {
        if ("FRESH".equals(level)) {
            return 5;
        }
        if ("COLD".equals(level)) {
            return 10;
        }
        if ("FROZEN".equals(level)) {
            return 45;
        }
        return 7;
    }

    private BigDecimal nvl(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
