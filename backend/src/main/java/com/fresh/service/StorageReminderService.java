package com.fresh.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 保鲜提醒主动化（创新点）：把订单页的「保鲜建议」升级为可主动触达的站内信，
 * 并联动菜谱推荐给出「今天先吃它 + 怎么做」。bizNo 按订单幂等，重复提醒不重复打扰。
 */
@Service
public class StorageReminderService {

    @Autowired
    private StorageAdviceService storageAdviceService;
    @Autowired
    private RecipeService recipeService;
    @Autowired
    private NotificationService notificationService;

    @SuppressWarnings("unchecked")
    public Map<String, Object> remind(Long userId, String orderNo) {
        // 订单本人校验与建议装配复用保鲜服务（不存在/非本人直接抛错）
        Map<String, Object> advice = storageAdviceService.adviceForUser(userId, orderNo);
        List<Map<String, Object>> items = (List<Map<String, Object>>) advice.get("items");
        Map<String, Object> first = items.get(0);
        String productName = String.valueOf(first.get("productName"));
        Object shelfLife = first.get("shelfLifeDays");

        String recipeName = null;
        try {
            Map<String, Object> rec = recipeService.recommend(userId, orderNo, null, 1);
            List<Map<String, Object>> recipes = (List<Map<String, Object>>) rec.get("recipes");
            if (!recipes.isEmpty()) {
                recipeName = String.valueOf(recipes.get(0).get("name"));
            }
        } catch (RuntimeException ignored) {
            // 菜谱推荐失败不影响提醒本身
        }

        String title = "保鲜提醒：建议优先食用「" + productName + "」";
        StringBuilder content = new StringBuilder("订单 ").append(orderNo)
                .append(" 中「").append(productName).append("」保质期最短（").append(shelfLife)
                .append(" 天），建议优先食用。");
        if (recipeName != null) {
            content.append("试试「").append(recipeName).append("」，缺的食材可直接加购。");
        }
        content.append("完整先吃顺序见订单详情页「保鲜与食用建议」。");

        boolean created = notificationService.createOnce(userId, "ORDER", title, content.toString(),
                "STORAGE_REMINDER:" + orderNo, "/order/" + orderNo);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("created", created);
        data.put("duplicate", !created);
        data.put("title", title);
        data.put("content", content.toString());
        data.put("productName", productName);
        data.put("recipeName", recipeName);
        return data;
    }
}
