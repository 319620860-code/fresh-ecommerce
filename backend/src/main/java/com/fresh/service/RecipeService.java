package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 菜谱推荐（内置菜谱库，不依赖外部数据）：按订单食材或指定商品匹配菜谱，
 * 返回「用到了哪些食材 / 还缺什么（可一键加购）」，与 AI 问答、保鲜建议共用食材口径。
 * 对标叮咚买菜「菜谱 × 食材」组合购。
 */
@Service
public class RecipeService {

    private static final List<Map<String, Object>> CATALOG = buildCatalog();

    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private ProductMapper productMapper;

    /**
     * @param orderNo   按订单食材匹配（订单本人）
     * @param productId 按单件商品匹配
     * @param limit     返回条数 1-6，默认 3
     */
    public Map<String, Object> recommend(Long userId, String orderNo, Long productId, int limit) {
        int n = Math.min(6, Math.max(1, limit));
        String source = "ALL";
        String basisOrderNo = null;
        Map<Long, String> basis = new LinkedHashMap<>();

        if (orderNo != null && !orderNo.trim().isEmpty()) {
            Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                    .eq(Order::getOrderNo, orderNo.trim()).last("limit 1"));
            if (order == null || !Objects.equals(order.getUserId(), userId)) {
                throw new BizException("订单不存在");
            }
            List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                    .eq(OrderItem::getOrderId, order.getId()));
            for (OrderItem it : items) {
                if (it.getProductId() != null) {
                    basis.putIfAbsent(it.getProductId(), it.getProductName());
                }
            }
            source = "ORDER";
            basisOrderNo = order.getOrderNo();
        } else if (productId != null) {
            Product p = productMapper.selectById(productId);
            if (p == null) {
                throw new BizException("商品不存在");
            }
            basis.put(p.getId(), p.getName());
            source = "PRODUCT";
        }

        List<Map<String, Object>> candidates = new ArrayList<>();
        for (Map<String, Object> recipe : CATALOG) {
            candidates.add(score(recipe, basis));
        }
        if (!basis.isEmpty()) {
            candidates.removeIf(c -> (Integer) c.get("matchCount") == 0);
        }
        candidates.sort(Comparator
                .comparingInt((Map<String, Object> c) -> -(Integer) c.get("matchCount"))
                .thenComparingInt(c -> (Integer) c.get("timeMinutes")));
        List<Map<String, Object>> recipes = new ArrayList<>();
        for (int i = 0; i < Math.min(n, candidates.size()); i++) {
            Map<String, Object> c = candidates.get(i);
            c.remove("matchCount");
            recipes.add(c);
        }

        List<Map<String, Object>> basisProducts = new ArrayList<>();
        basis.forEach((id, name) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("name", name);
            basisProducts.add(m);
        });

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("source", source);
        data.put("orderNo", basisOrderNo);
        data.put("basisProducts", basisProducts);
        data.put("recipes", recipes);
        return data;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> score(Map<String, Object> recipe, Map<Long, String> basis) {
        Map<String, Object> out = new LinkedHashMap<>(recipe);
        List<Map<String, Object>> ingredients = (List<Map<String, Object>>) recipe.get("ingredients");
        List<String> matched = new ArrayList<>();
        List<Map<String, Object>> missing = new ArrayList<>();
        Set<Long> matchedIds = new LinkedHashSet<>();
        for (Map<String, Object> ing : ingredients) {
            Long pid = (Long) ing.get("productId");
            boolean hit = pid != null && basis.containsKey(pid) && matchedIds.add(pid);
            Map<String, Object> miss = new LinkedHashMap<>();
            miss.put("name", ing.get("name"));
            miss.put("productId", pid);
            if (hit) {
                matched.add((String) ing.get("name"));
            } else {
                missing.add(miss);
            }
        }
        out.put("matched", matched);
        out.put("missing", missing);
        out.put("matchCount", matched.size());
        out.put("reason", matched.isEmpty() ? "为你精选" : "用到了「" + String.join("」「", matched) + "」");
        return out;
    }

    private static List<Map<String, Object>> buildCatalog() {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(recipe("tomato-egg", "番茄炒蛋", "🍅", "快手家常", 10, "简单",
                List.of(ing("有机西红柿", 13L, "2 个"), ing("散养土鸡蛋", 7L, "3 枚"), ing("葱花", null, "少许")),
                steps("西红柿切块，鸡蛋打散加少许盐", "热油滑炒鸡蛋至凝固盛出", "爆香葱花下西红柿炒软", "回锅鸡蛋翻匀出锅")));
        list.add(recipe("spinach-soup", "菠菜蛋花汤", "🥬", "快手家常", 10, "简单",
                List.of(ing("有机菠菜", 12L, "1 把"), ing("散养土鸡蛋", 7L, "1 枚"), ing("香油", null, "几滴")),
                steps("菠菜洗净焯水 10 秒", "清水烧开下菠菜", "淋入蛋液搅出蛋花", "点香油出锅")));
        list.add(recipe("garlic-shrimp", "蒜蓉粉丝蒸虾", "🦐", "周末硬菜", 25, "中等",
                List.of(ing("厄瓜多尔冻白虾", 9L, "10 只"), ing("粉丝", null, "1 把"), ing("蒜蓉", null, "2 头")),
                steps("白虾解冻开背去虾线", "粉丝泡软垫底摆虾", "铺蒜蓉大火蒸 8 分钟", "淋热油与蒸鱼豉油")));
        list.add(recipe("steamed-crab", "清蒸大闸蟹", "🦀", "周末硬菜", 20, "简单",
                List.of(ing("阳澄湖大闸蟹", 10L, "4 只"), ing("姜醋汁", null, "1 碟")),
                steps("蟹刷净绑好肚皮朝上", "水开后大火蒸 12-15 分钟", "配姜醋汁趁热吃")));
        list.add(recipe("white-cut-chicken", "白切清远鸡", "🐔", "周末硬菜", 45, "中等",
                List.of(ing("清远鸡", 8L, "半只"), ing("姜葱蘸料", null, "1 碟")),
                steps("整鸡冷水下锅加姜片", "水开转小火浸煮 25 分钟", "捞出过冰水收紧鸡皮", "斩件配姜葱蘸料")));
        list.add(recipe("steak-spinach", "香煎牛排配菠菜", "🥩", "一人食", 15, "中等",
                List.of(ing("精品牛排", 14L, "1 块"), ing("有机菠菜", 12L, "1 把"), ing("黄油黑胡椒", null, "适量")),
                steps("牛排回温吸干水分撒盐", "大火每面煎 90 秒", "下黄油淋面静置 5 分钟", "菠菜快炒垫底摆盘")));
        list.add(recipe("dim-sum", "虾饺时蔬蒸点", "🥟", "一人食", 15, "简单",
                List.of(ing("手工虾饺皇", 11L, "8 只"), ing("有机菠菜", 12L, "1 把")),
                steps("虾饺水开后蒸 8 分钟", "菠菜焯水切段", "配醋碟一起吃")));
        list.add(recipe("fruit-cup", "水果酸奶杯", "🍓", "早餐轻食", 5, "简单",
                List.of(ing("丹东 99 草莓", 3L, "6 颗"), ing("云南蓝莓", 4L, "1 盒"),
                        ing("山东烟台红富士苹果", 1L, "半个"), ing("酸奶", null, "1 杯")),
                steps("水果洗净切块", "杯底铺酸奶", "码上水果再淋一层酸奶")));
        list.add(recipe("lamb-chop", "香煎羊排", "🍖", "周末硬菜", 30, "中等",
                List.of(ing("内蒙古草原羔羊腿", 6L, "2 块"), ing("迷迭香", null, "少许")),
                steps("羊排解冻擦干撒盐黑胡椒", "热锅每面煎 2 分钟", "加迷迭香黄油淋面", "静置 5 分钟切块")));
        list.add(recipe("apple-soup", "苹果银耳羹", "🍎", "早餐轻食", 60, "简单",
                List.of(ing("山东烟台红富士苹果", 1L, "1 个"), ing("银耳", null, "半朵"), ing("冰糖", null, "适量")),
                steps("银耳泡发撕小朵炖 40 分钟", "苹果切块下锅再炖 15 分钟", "加冰糖融化即可")));
        return list;
    }

    private static Map<String, Object> recipe(String id, String name, String emoji, String scene,
                                              int timeMinutes, String difficulty,
                                              List<Map<String, Object>> ingredients, String... steps) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", id);
        r.put("name", name);
        r.put("emoji", emoji);
        r.put("scene", scene);
        r.put("timeMinutes", timeMinutes);
        r.put("difficulty", difficulty);
        r.put("ingredients", ingredients);
        r.put("steps", List.of(steps));
        return r;
    }

    private static Map<String, Object> ing(String name, Long productId, String amount) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("productId", productId);
        m.put("amount", amount);
        return m;
    }

    private static String[] steps(String... s) {
        return s;
    }
}
