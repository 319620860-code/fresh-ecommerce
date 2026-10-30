package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.entity.Category;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 订单保鲜与食用建议（只读）：
 * 按订单商品快照关联商品档案，给出「先吃谁、怎么存」的排序与提示，
 * 对标盒马 AI 冰箱场景的静态版——把损耗治理从平台侧（临期折扣）延伸到用户侧（先吃提醒）。
 */
@Service
public class StorageAdviceService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private CategoryMapper categoryMapper;

    /** 当前用户自己的订单才能取建议；orderNo 全局唯一，按 userId 二次校验防越权 */
    public Map<String, Object> adviceForUser(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !Objects.equals(order.getUserId(), userId)) {
            throw new BizException("订单不存在");
        }
        List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, order.getId()).orderByAsc(OrderItem::getId));
        if (items.isEmpty()) {
            throw new BizException("订单暂无商品，无法生成保鲜建议");
        }

        Set<Long> productIds = items.stream().map(OrderItem::getProductId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Product> products = new HashMap<>();
        if (!productIds.isEmpty()) {
            for (Product p : productMapper.selectBatchIds(productIds)) {
                products.put(p.getId(), p);
            }
        }
        Set<Long> categoryIds = products.values().stream().map(Product::getCategoryId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> categoryNames = new HashMap<>();
        if (!categoryIds.isEmpty()) {
            for (Category c : categoryMapper.selectBatchIds(categoryIds)) {
                categoryNames.put(c.getId(), c.getName());
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (OrderItem it : items) {
            Product p = it.getProductId() == null ? null : products.get(it.getProductId());
            int shelfLife = p != null && p.getShelfLifeDays() != null && p.getShelfLifeDays() > 0
                    ? p.getShelfLifeDays() : 7;
            String level = it.getFreshnessLevel() != null && !it.getFreshnessLevel().isEmpty()
                    ? it.getFreshnessLevel()
                    : (p != null && p.getFreshnessLevel() != null ? p.getFreshnessLevel() : "FRESH");
            String categoryName = p != null && p.getCategoryId() != null
                    ? categoryNames.getOrDefault(p.getCategoryId(), "其他") : "其他";
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("productId", it.getProductId());
            row.put("productName", it.getProductName());
            row.put("quantity", it.getQuantity());
            row.put("categoryName", categoryName);
            row.put("shelfLifeDays", shelfLife);
            row.put("freshnessLevel", level);
            row.put("storageTip", tipFor(level, categoryName));
            row.put("_sortKey", shelfLife * 10 + levelRank(level));
            rows.add(row);
        }
        rows.sort(Comparator.comparingInt(r -> (Integer) r.get("_sortKey")));
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            row.remove("_sortKey");
            row.put("eatOrder", i + 1);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNo", order.getOrderNo());
        data.put("orderStatus", order.getStatus());
        data.put("itemCount", rows.size());
        Map<String, Object> first = rows.get(0);
        data.put("eatFirst", first.get("productName"));
        data.put("summary", "共 " + rows.size() + " 件商品：" + rows.get(0).get("productName")
                + " 保质期最短（" + rows.get(0).get("shelfLifeDays") + " 天），建议优先食用；"
                + "冷冻类商品可 -18℃ 长期保存，食用前按序取用更不浪费。");
        data.put("items", rows);
        data.put("generatedAt", LocalDateTime.now().format(TS));
        return data;
    }

    /** 温层优先于品类：冷冻 > 冷藏 > 常温；同保质期时先吃保存条件更苛刻的 */
    private static int levelRank(String level) {
        switch (level == null ? "" : level) {
            case "FROZEN":
                return 0;
            case "COLD":
                return 1;
            default:
                return 2;
        }
    }

    static String tipFor(String level, String categoryName) {
        if ("FROZEN".equals(level)) {
            return "-18℃ 冷冻保存；食用前提前解冻，解冻后 24 小时内吃完，避免反复冻融";
        }
        if ("COLD".equals(level)) {
            return "0~4℃ 冷藏保存；冰鲜类建议 24 小时内食用口感最佳";
        }
        String cat = categoryName == null ? "" : categoryName;
        if (cat.contains("果") || cat.contains("莓")) {
            return "阴凉通风或冷藏保存；莓类易霉变，建议 2~3 天内吃完，食用前再清洗";
        }
        if (cat.contains("菜") || cat.contains("豆")) {
            return "冷藏保鲜袋保存，食用前再清洗；叶菜建议 2 天内吃完";
        }
        if (cat.contains("蛋")) {
            return "冷藏保存，大头朝上放置；避免与生肉混放";
        }
        if (cat.contains("乳") || cat.contains("烘焙")) {
            return "冷藏保存；开封后尽快食用，注意包装上的保质期标注";
        }
        return "冷藏保存，尽快食用；按包装标注的保质期为准";
    }
}
