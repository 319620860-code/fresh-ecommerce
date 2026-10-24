package com.fresh.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 生鲜同义词 / 口语别名映射（内存静态词典，演示与中小规模足够；生产可下沉至 DB / 配置中心）。
 *
 * <p>用途：
 * <ul>
 *   <li>搜索扩展：用户输入「番茄」可命中商品名含「西红柿」的条目，降低搜索无结果率；</li>
 *   <li>纠错建议：搜索无结果时，返回同组其它词作为「你是不是想找」建议。</li>
 * </ul>
 *
 * <p>匹配策略：以「组」为单位，组内含多个等价/近义表述；查询时把输入词扩展为整组词做 OR 匹配。
 * 组按出现顺序去重保留，保证建议展示稳定。
 */
public final class SearchSynonyms {

    /** 同义词组（等价表述放一组） */
    private static final List<List<String>> GROUPS = List.of(
            List.of("番茄", "西红柿", "洋柿子"),
            List.of("土豆", "马铃薯", "洋芋"),
            List.of("小番茄", "圣女果", "樱桃番茄"),
            List.of("玉米", "苞谷", "玉蜀黍"),
            List.of("黄瓜", "青瓜", "胡瓜"),
            List.of("茄子", "矮瓜", "紫茄"),
            List.of("青椒", "甜椒", "柿子椒"),
            List.of("虾仁", "虾肉", "虾仁肉"),
            List.of("白虾", "基围虾", "对虾", "明虾"),
            List.of("香蕉", "甘蕉"),
            List.of("草莓", "士多啤梨"),
            List.of("菠萝", "凤梨"),
            List.of("猕猴桃", "奇异果"),
            List.of("百香果", "鸡蛋果"),
            List.of("榴莲", "猫山王"),
            List.of("酸奶", "酸牛奶", "发酵乳"),
            List.of("牛奶", "鲜奶", "牛乳"),
            List.of("猪肉", "猪肉糜", "猪瘦肉"),
            List.of("牛肉", "牛腩", "牛里脊"),
            List.of("鸡蛋", "土鸡蛋", "柴鸡蛋"),
            List.of("西兰花", "青花菜", "绿菜花"),
            List.of("生菜", "叶用莴苣"),
            List.of("胡萝卜", "红萝卜", "胡萝卜"),
            List.of("白菜", "大白菜", "黄芽白"),
            List.of("橙子", "甜橙", "柳橙"),
            List.of("苹果", "红富士", "平安果")
    );

    /** 词 → 所在组（用于快速反查） */
    private static final Map<String, List<String>> WORD_TO_GROUP = buildIndex();

    private SearchSynonyms() {
    }

    private static Map<String, List<String>> buildIndex() {
        Map<String, List<String>> index = new LinkedHashMap<>();
        for (List<String> group : GROUPS) {
            for (String word : group) {
                // 以组首词为「标准词」，整组共享同一标准词，保证建议结果稳定
                index.put(word, group);
            }
        }
        return Collections.unmodifiableMap(index);
    }

    /**
     * 把输入词扩展为同义词组（含原词）。输入为空或不在词典中时返回仅含原词的列表。
     * 例如输入「番茄」→ ["番茄", "西红柿", "洋柿子"]。
     */
    public static List<String> expand(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return Collections.emptyList();
        }
        String kw = keyword.trim();
        List<String> group = WORD_TO_GROUP.get(kw);
        if (group == null) {
            return List.of(kw);
        }
        return new ArrayList<>(group);
    }

    /**
     * 返回与输入词同组、但不同于输入词的「建议词」（用于搜索无结果时的纠错提示）。
     * 无同义词时返回空列表。
     */
    public static List<String> suggest(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return Collections.emptyList();
        }
        String kw = keyword.trim();
        List<String> group = WORD_TO_GROUP.get(kw);
        if (group == null) {
            return Collections.emptyList();
        }
        List<String> others = new ArrayList<>();
        for (String w : group) {
            if (!w.equals(kw)) {
                others.add(w);
            }
        }
        return others;
    }
}
