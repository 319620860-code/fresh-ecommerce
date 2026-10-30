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
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 站内 AI 导购/客服问答（规则引擎，不依赖外部大模型）：
 * 参数设计对标盒马 AIAsk：问句 + 入口来源（entry）+ 上下文（productId / orderNo）+ 会话与问题号
 * （sessionId / questionId），使回答总能带上「用户从哪来、在问哪件商品/哪一单」的上下文。
 */
@Service
public class AiAssistantService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    static final String ANSWER_REFUND = "生鲜订单签收前可直接取消，取消即全额退回；已签收或已完成订单可在收货后 7 天内申请售后退款。商家审核不通过时可申请平台介入，平台核实后直接退款。";
    static final String ANSWER_DELIVERY = "本平台支持半小时达与次日达两种配送；配送范围按收货地址所在城市匹配配送区域，满额免运费（以结算页为准）；冷链商品全程温控，一旦超温会暂缓发货并站内信通知。";
    static final String ANSWER_PROMO = "可在「优惠活动」页查看满减、临期折扣与优惠券；结算时系统自动匹配最优优惠组合。";
    static final String ANSWER_STORAGE_GENERIC = "生鲜到手后：叶菜 2 天内吃完、莓类 2~3 天、冰鲜 24 小时内、冷冻 -18℃ 可长期保存；订单详情页已按保质期为你排好「先吃顺序」。";
    static final String ANSWER_FALLBACK = "我可以帮你查：保质期与保鲜建议、配送与运费、售后与退款、优惠活动。带上商品或订单号问我更准。";

    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private CategoryMapper categoryMapper;
    @Autowired
    private StorageAdviceService storageAdviceService;
    @Autowired
    private RecipeService recipeService;
    @Autowired
    private AiLlmService aiLlmService;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;

    private static final String LLM_SYSTEM_PROMPT =
            "你是生鲜电商「鲜达生鲜」的客服导购助手。只回答与生鲜购买、保鲜储存、配送、售后、优惠、菜谱相关的问题；"
            + "使用简体中文，回答不超过 120 字，语气友好、直接可执行。"
            + "以「平台标准口径」为事实依据，不要编造订单状态、物流位置或未提供的优惠。"
            + "用户在问某种食材怎么保存、怎么吃、多久能到等生鲜问题时，必须直接给出具体建议，"
            + "禁止以“只能协助生鲜购物”等理由拒答；即使问题中的食材与当前商品不同，也按用户所问回答。"
            + "与生鲜购物完全无关的问题，再礼貌说明你只能协助生鲜相关事项。";

    public Map<String, Object> ask(Long userId, String question, String entry, Long productId,
                                   String orderNo, String sessionId, String questionId) {
        String q = normalize(question);
        if (q.isEmpty()) {
            throw new BizException("请先输入你的问题");
        }
        String intent = detectIntent(q, productId);
        String answer;
        List<String> suggestions = new ArrayList<>();

        if ("REFUND".equals(intent)) {
            answer = ANSWER_REFUND;
            suggestions.add("我的订单可以取消吗？");
            suggestions.add("售后多久到账？");
        } else if ("STORAGE".equals(intent)) {
            String viaOrder = answerFromOrder(userId, orderNo);
            if (viaOrder != null) {
                answer = viaOrder;
            } else if (productId != null) {
                Product p = productMapper.selectById(productId);
                answer = p == null ? ANSWER_STORAGE_GENERIC
                        : "「" + p.getName() + "」保质期 " + shelfLife(p) + " 天；"
                        + StorageAdviceService.tipFor(levelOf(p), categoryName(p));
            } else {
                answer = ANSWER_STORAGE_GENERIC;
            }
            suggestions.add("订单里的东西先吃哪个？");
            suggestions.add("冷冻的怎么解冻？");
        } else if ("DELIVERY".equals(intent)) {
            answer = ANSWER_DELIVERY;
            suggestions.add("现在下单多久能到？");
            suggestions.add("冷链商品会超温吗？");
        } else if ("PROMO".equals(intent)) {
            answer = ANSWER_PROMO;
            suggestions.add("今天有什么优惠？");
            suggestions.add("临期折扣怎么算？");
        } else if ("RECIPE".equals(intent)) {
            String[] r = answerFromRecipes(userId, orderNo, productId, q);
            answer = r[0];
            suggestions.add("番茄炒蛋怎么做？");
            suggestions.add("还缺什么食材？");
        } else if ("PRODUCT".equals(intent)) {
            Product p = productMapper.selectById(productId);
            if (p == null) {
                answer = ANSWER_FALLBACK;
            } else {
                answer = "「" + p.getName() + "」现价 ¥" + p.getPrice() + "，产地 " + p.getOriginPlace()
                        + "，保质期 " + shelfLife(p) + " 天，" + levelText(levelOf(p)) + "；"
                        + StorageAdviceService.tipFor(levelOf(p), categoryName(p));
            }
            suggestions.add("这个怎么保存？");
            suggestions.add("有优惠吗？");
        } else {
            answer = ANSWER_FALLBACK;
            suggestions.add("叶菜能放几天？");
            suggestions.add("多久能送到？");
            suggestions.add("怎么申请退款？");
        }

        // 真实大模型润色/作答：以规则回答为事实依据，失败/超时/超频静默回退规则口径
        String source = "rule";
        String llmAnswer = askLlm(userId, q, intent, productId, orderNo, answer);
        if (StringUtils.hasText(llmAnswer) && !isRefusal(llmAnswer)) {
            answer = llmAnswer;
            source = "llm";
        }

        String sid = blank(sessionId) ? UUID.randomUUID().toString() : sessionId.trim();
        String qid = blank(questionId) ? "q-" + System.currentTimeMillis() : questionId.trim();
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("entry", blank(entry) ? "unknown" : entry.trim());
        context.put("productId", productId);
        context.put("orderNo", blank(orderNo) ? null : orderNo.trim());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sessionId", sid);
        data.put("questionId", qid);
        data.put("intent", intent);
        data.put("answer", answer);
        data.put("suggestions", suggestions);
        data.put("context", context);
        data.put("source", source);
        data.put("answeredAt", LocalDateTime.now().format(TS));
        return data;
    }

    /**
     * 组装不含隐私（手机号/详细地址）的业务上下文，交给大模型作答；
     * 未配置 Key、超时、限流或异常均返回 null，由调用方保留规则回答。
     */
    private String askLlm(Long userId, String question, String intent, Long productId,
                          String orderNo, String ruleAnswer) {
        if (!aiLlmService.enabled()) {
            return null;
        }
        StringBuilder prompt = new StringBuilder();
        prompt.append("平台标准口径：").append(ruleAnswer).append('\n');
        prompt.append("意图：").append(intent).append('\n');
        if (productId != null) {
            Product p = productMapper.selectById(productId);
            if (p != null) {
                prompt.append("商品：").append(p.getName()).append("，现价 ¥").append(p.getPrice())
                        .append("，产地 ").append(p.getOriginPlace())
                        .append("，保质期 ").append(shelfLife(p)).append(" 天，")
                        .append(levelText(levelOf(p))).append('\n');
            }
        }
        if (!blank(orderNo)) {
            Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                    .eq(Order::getOrderNo, orderNo.trim())
                    .eq(Order::getUserId, userId)
                    .last("limit 1"));
            if (order != null) {
                List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, order.getId()).last("limit 3"));
                prompt.append("订单：").append(order.getOrderNo()).append("，当前状态：")
                        .append(orderStatusText(order.getStatus()));
                if (!items.isEmpty()) {
                    prompt.append("，商品：").append(items.stream().map(OrderItem::getProductName)
                            .filter(Objects::nonNull).collect(java.util.stream.Collectors.joining("、")));
                }
                prompt.append('\n');
            }
        }
        prompt.append("用户问题：").append(question);
        return aiLlmService.answer(userId, LLM_SYSTEM_PROMPT, prompt.toString());
    }

    /** 模型偶发“只能协助生鲜”式拒答时丢弃，保留规则口径 */
    private static boolean isRefusal(String answer) {
        return answer.contains("只能协助生鲜") || answer.contains("咨询专门的")
                || answer.contains("无法回答") || answer.contains("抱歉，您问的是");
    }

    private static String orderStatusText(String status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case "CREATED" -> "待支付";
            case "PAID" -> "已支付，商家备货中";
            case "SHIPPED" -> "配送中";
            case "DELIVERED" -> "已送达";
            case "COMPLETED" -> "已完成";
            case "CANCELLED" -> "已取消";
            case "REFUNDED" -> "已退款";
            default -> status;
        };
    }

    /** 带订单上下文：返回订单的保鲜建议摘要；订单不存在/不属于本人时返回 null（随后走商品或通用建议） */
    private String answerFromOrder(Long userId, String orderNo) {
        if (blank(orderNo)) {
            return null;
        }
        try {
            Map<String, Object> advice = storageAdviceService.adviceForUser(userId, orderNo.trim());
            List<Map<String, Object>> items = castItems(advice.get("items"));
            if (items.isEmpty()) {
                return null;
            }
            StringBuilder sb = new StringBuilder("你的订单共 ").append(items.size()).append(" 件商品：");
            sb.append("建议先吃「").append(items.get(0).get("productName")).append("」（保质期 ")
                    .append(items.get(0).get("shelfLifeDays")).append(" 天）");
            if (items.size() > 1) {
                sb.append("，其次「").append(items.get(1).get("productName")).append("」");
            }
            if (items.size() > 2) {
                sb.append("……");
            }
            sb.append("；完整食用顺序见订单详情页「保鲜与食用建议」。");
            return sb.toString();
        } catch (BizException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castItems(Object raw) {
        return raw instanceof List ? (List<Map<String, Object>>) raw : List.of();
    }

    /**
     * 菜谱意图回答：问句命中菜谱名 → 给分步做法；否则按订单/商品上下文推荐两道菜并说明用到的食材。
     * 订单不存在/不属于本人时静默降级为商品或通用推荐（不泄露订单是否存在）。
     */
    @SuppressWarnings("unchecked")
    private String[] answerFromRecipes(Long userId, String orderNo, Long productId, String q) {
        Map<String, Object> rec;
        try {
            rec = recipeService.recommend(userId, orderNo, productId, 3);
        } catch (BizException e) {
            rec = null;
        }
        if (rec == null || ((List<?>) rec.get("recipes")).isEmpty()) {
            return new String[]{"暂时没有找到合适的菜谱，你可以告诉我想吃什么（例如「番茄炒蛋怎么做」），或先去逛逛食材。"};
        }
        List<Map<String, Object>> recipes = (List<Map<String, Object>>) rec.get("recipes");
        // 问句里指定了菜名 → 直接给做法
        for (Map<String, Object> r : recipes) {
            String name = (String) r.get("name");
            if (q.contains(name)) {
                List<String> steps = (List<String>) r.get("steps");
                StringBuilder sb = new StringBuilder("「" + name + "」做法：");
                for (int i = 0; i < steps.size(); i++) {
                    sb.append(i + 1).append(") ").append(steps.get(i)).append("；");
                }
                sb.setLength(sb.length() - 1);
                sb.append("。约 ").append(r.get("timeMinutes")).append(" 分钟，难度")
                        .append(r.get("difficulty")).append("。");
                return new String[]{sb.toString()};
            }
        }
        int show = Math.min(2, recipes.size());
        StringBuilder sb = new StringBuilder(show == 2 ? "推荐两道菜：" : "推荐一道菜：");
        for (int i = 0; i < show; i++) {
            Map<String, Object> r = recipes.get(i);
            List<String> matched = (List<String>) r.get("matched");
            sb.append(i == 0 ? "①" : "②").append(r.get("name")).append("（").append(r.get("timeMinutes"))
                    .append(" 分钟，").append(r.get("difficulty"));
            if (matched != null && !matched.isEmpty()) {
                sb.append("，用到了「").append(String.join("」「", matched)).append("」");
            }
            sb.append("）").append(i < show - 1 ? "；" : "。");
        }
        sb.append("想吃哪道，我把分步做法发给你；缺的食材也能直接一键加购。");
        return new String[]{sb.toString()};
    }

    private static String detectIntent(String q, Long productId) {
        String s = q.toLowerCase();
        if (containsAny(s, "退款", "退货", "售后", "赔付", "赔偿", "退钱", "能退吗", "取消订单")) {
            return "REFUND";
        }
        if (containsAny(s, "保存", "保鲜", "存放", "保质", "变质", "过期", "冷冻", "冷藏", "多久能吃", "先吃", "放几天", "能放", "贮存", "冰箱")) {
            return "STORAGE";
        }
        if (containsAny(s, "配送", "多久", "什么时候", "多长时间", "几时到", "几点到", "运费", "起送", "送达", "冷链")) {
            return "DELIVERY";
        }
        if (containsAny(s, "优惠", "券", "折扣", "满减", "活动")) {
            return "PROMO";
        }
        if (containsAny(s, "菜谱", "吃什么", "怎么做", "做菜", "做饭", "晚餐", "晚饭", "早餐", "午餐", "今晚")) {
            return "RECIPE";
        }
        return productId == null ? "FALLBACK" : "PRODUCT";
    }

    private static boolean containsAny(String s, String... keys) {
        for (String k : keys) {
            if (s.contains(k)) {
                return true;
            }
        }
        return false;
    }

    static String normalize(String question) {
        if (question == null) {
            return "";
        }
        String s = question.replaceAll("[\\p{Cntrl}]", " ").trim();
        return s.length() > 200 ? s.substring(0, 200) : s;
    }

    private static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static int shelfLife(Product p) {
        return p.getShelfLifeDays() != null && p.getShelfLifeDays() > 0 ? p.getShelfLifeDays() : 7;
    }

    private static String levelOf(Product p) {
        return p.getFreshnessLevel() == null || p.getFreshnessLevel().isEmpty() ? "FRESH" : p.getFreshnessLevel();
    }

    private static String levelText(String level) {
        if ("FROZEN".equals(level)) {
            return "-18℃ 冷冻";
        }
        if ("COLD".equals(level)) {
            return "0~4℃ 冷藏";
        }
        return "常温/冷藏均可";
    }

    private String categoryName(Product p) {
        if (p == null || p.getCategoryId() == null) {
            return null;
        }
        Category c = categoryMapper.selectById(p.getCategoryId());
        return c == null ? null : c.getName();
    }
}
