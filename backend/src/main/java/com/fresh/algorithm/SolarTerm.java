package com.fresh.algorithm;

import java.time.LocalDate;
import java.util.List;

/**
 * 24 节气与当季时令主题（消费者端「节气秒杀专场」页头取数）。
 *
 * <p>节气起始日采用公历近似固定日，与演示镜像 {@code web-preview/lib/solar-term.js} 的
 * TERMS 表逐行同口径：同一天在两侧必须算出同一个节气、同一句提示，否则专场页在演示站与
 * 真后端会显示不同的节令文案。</p>
 *
 * <p>本类只做「今天落在哪个节气」这一件事。活动是不是节气专场，看的是活动行的
 * {@code source='solar-term'}（商家在活动推荐里采纳时写入，见
 * {@code MerchantActivityServiceImpl#normalizeSource}），不是靠标题里有没有节气名猜的——
 * 标题是商家可改字段，用它判类会随改价改名漂移。</p>
 */
public final class SolarTerm {

    /** 节气：名、起始（月,日）、季节码、季节汉字、主题、运营提示 */
    public record Term(String name, int startMonth, int startDay, String season,
                       String seasonLabel, String theme, String tip) {
    }

    /** 当前节气 + 下一个节气名（页头要展示「霜降 · 下一个 立冬」这样的区间感） */
    public record Current(Term term, String nextName) {
    }

    private static final List<Term> TERMS = List.of(
            new Term("小寒", 1, 5, "WINTER", "冬", "温补御寒", "天寒地冻，温补食材走俏"),
            new Term("大寒", 1, 20, "WINTER", "冬", "年货囤鲜", "年关将至，囤货与礼盒需求上升"),
            new Term("立春", 2, 4, "SPRING", "春", "咬春尝鲜", "万物始生，清爽时蔬受捧"),
            new Term("雨水", 2, 19, "SPRING", "春", "春雨茵茵", "春雨润物，绿叶菜旺销"),
            new Term("惊蛰", 3, 6, "SPRING", "春", "春雷唤醒", "惊蛰吃梨，润肺时令"),
            new Term("春分", 3, 21, "SPRING", "春", "平分春色", "春菜集中上市，尝鲜正当时"),
            new Term("清明", 4, 5, "SPRING", "春", "踏青食青", "清明食青，踏青野餐需求旺"),
            new Term("谷雨", 4, 20, "SPRING", "春", "雨生百谷", "采茶时节，鲜嫩春味尾声"),
            new Term("立夏", 5, 6, "SUMMER", "夏", "夏令开胃", "立夏尝三鲜，果味渐浓"),
            new Term("小满", 5, 21, "SUMMER", "夏", "苦夏清补", "小满苦菜秀，清热食材升温"),
            new Term("芒种", 6, 6, "SUMMER", "夏", "忙于尝新", "芒种煮梅，夏令水果旺季"),
            new Term("夏至", 6, 21, "SUMMER", "夏", "消暑纳凉", "夏至暑热，消暑瓜果爆量"),
            new Term("小暑", 7, 7, "SUMMER", "夏", "三伏开胃", "入伏前后，清淡解暑走俏"),
            new Term("大暑", 7, 23, "SUMMER", "夏", "盛夏避暑", "一年最热，冰镇瓜果刚需"),
            new Term("立秋", 8, 8, "AUTUMN", "秋", "贴秋膘", "立秋贴膘，肉禽与润燥果"),
            new Term("处暑", 8, 23, "AUTUMN", "秋", "暑去润燥", "处暑润燥，时令水果丰富"),
            new Term("白露", 9, 8, "AUTUMN", "秋", "秋燥食养", "白露吃龙眼，润燥滋补"),
            new Term("秋分", 9, 23, "AUTUMN", "秋", "平分秋色", "秋分蟹肥，秋果丰盛"),
            new Term("寒露", 10, 8, "AUTUMN", "秋", "寒露秋深", "寒露柿红，坚果薯类旺"),
            new Term("霜降", 10, 23, "AUTUMN", "秋", "秋末进补", "霜降进补，根茎与肉禽"),
            new Term("立冬", 11, 7, "WINTER", "冬", "入冬温补", "立冬补冬，温补食材起量"),
            new Term("小雪", 11, 22, "WINTER", "冬", "冬藏蓄能", "小雪腌腊，囤货需求升"),
            new Term("大雪", 12, 7, "WINTER", "冬", "隆冬暖食", "大雪进补，火锅食材热"),
            new Term("冬至", 12, 22, "WINTER", "冬", "数九暖冬", "冬至团圆，传统食俗旺")
    );

    /** 活动来源标记值：商家在「活动推荐」采纳节气推荐时由前端写入 */
    public static final String SOURCE_SOLAR_TERM = "solar-term";

    private SolarTerm() {
    }

    /**
     * 当前所处节气（含下一节气名）。跨年回绕：1 月 1 日落在上一年 12 月的冬至，
     * 与镜像 {@code currentTerm} 的「取最后一个不大于今天的起始日」完全一致。
     */
    public static Current current(LocalDate date) {
        int cur = date.getMonthValue() * 100 + date.getDayOfMonth();
        int idx = 0;
        for (int i = 0; i < TERMS.size(); i++) {
            Term t = TERMS.get(i);
            if (cur >= t.startMonth() * 100 + t.startDay()) {
                idx = i;
            }
        }
        Term hit = TERMS.get(idx);
        Term next = TERMS.get((idx + 1) % TERMS.size());
        return new Current(hit, next.name());
    }

    /** 展示用主标题，如「霜降 · 秋末进补」 */
    public static String displayName(Current c) {
        return c.term().name() + " · " + c.term().theme();
    }
}
