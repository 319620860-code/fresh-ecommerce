package com.fresh.algorithm;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 销量预测外生因子（论文「不足与展望」4.1：融合节假日/节令 + 可选天气）。
 *
 * <p>三个候选时序模型（MA7 / Holt 线性 / Holt-Winters）只刻画「历史自相关」，对外生冲击
 * （节假日囤货、节令食品、极端天气）无能为力。本类在不引入任何外部依赖的前提下，把这类
 * 外生因子以<b>乘性系数</b>形式叠加到模型输出上，使预测更贴近真实业务：</p>
 * <ul>
 *   <li><b>节假日 / 节令</b>：本地静态系数表（{@link #holidayFactor}），覆盖元旦、春节、情人节、
 *       劳动节、端午、中秋国庆、圣诞跨年等，零 DB、零 API；</li>
 *   <li><b>天气</b>：通过 {@link WeatherFactor} 接口预留插槽，默认 {@link NoopWeatherFactor}
 *       （恒 1.0），可由 {@link ConfigurableWeatherFactor} 按配置表生效，或由未来的真实
 *       气象 API 实现接管。</li>
 * </ul>
 */
public final class DemandFactors {

    private DemandFactors() {
    }

    private static final DateTimeFormatter MD = DateTimeFormatter.ofPattern("MM-dd");
    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /** 固定公历节假日/节令乘性因子（相对平日）：>1 需求走高。 */
    private static final Map<String, Double> HOLIDAY_FACTORS = Map.ofEntries(
            Map.entry("01-01", 1.20),  // 元旦
            Map.entry("02-14", 1.30),  // 情人节（礼盒/鲜花/巧克力）
            Map.entry("03-08", 1.15),  // 妇女节
            Map.entry("05-01", 1.25),  // 劳动节
            Map.entry("05-02", 1.22),
            Map.entry("05-03", 1.22),
            Map.entry("05-04", 1.20),
            Map.entry("05-05", 1.20),
            Map.entry("06-01", 1.15),  // 儿童节
            Map.entry("06-10", 1.15),  // 端午（示例公历近似，演示用）
            Map.entry("09-10", 1.10),  // 教师节
            Map.entry("10-01", 1.30),  // 国庆
            Map.entry("10-02", 1.30),
            Map.entry("10-03", 1.30),
            Map.entry("10-04", 1.30),
            Map.entry("10-05", 1.30),
            Map.entry("10-06", 1.30),
            Map.entry("10-07", 1.30),
            Map.entry("12-24", 1.20),  // 平安夜
            Map.entry("12-25", 1.20),  // 圣诞
            Map.entry("12-31", 1.25)   // 跨年
    );

    /** 春节（农历，不固定）：内置近年公历近似区间，演示「节令窗口」抬高。 */
    private static final Map<String, Double> SPRING_FESTIVAL = Map.ofEntries(
            Map.entry("2025-01-28", 1.45), Map.entry("2025-01-29", 1.50),
            Map.entry("2025-01-30", 1.50), Map.entry("2025-01-31", 1.45),
            Map.entry("2025-02-01", 1.40), Map.entry("2025-02-02", 1.35),
            Map.entry("2026-02-15", 1.45), Map.entry("2026-02-16", 1.45),
            Map.entry("2026-02-17", 1.50), Map.entry("2026-02-18", 1.50),
            Map.entry("2026-02-19", 1.45), Map.entry("2026-02-20", 1.40),
            Map.entry("2026-02-21", 1.35), Map.entry("2026-02-22", 1.30),
            Map.entry("2027-02-06", 1.45), Map.entry("2027-02-07", 1.50),
            Map.entry("2027-02-08", 1.50), Map.entry("2027-02-09", 1.45)
    );

    /** 节令食品关键词（用于节令备注，便于前端解释「为何某天偏高」）。 */
    private static final Map<String, String> FESTIVAL_LABEL = Map.ofEntries(
            Map.entry("02-14", "情人节"),
            Map.entry("06-10", "端午"),
            Map.entry("10-01", "国庆"),
            Map.entry("12-24", "平安夜"),
            Map.entry("12-25", "圣诞"),
            Map.entry("12-31", "跨年")
    );

    /** 返回某日节假日/节令乘性因子（无则 1.0）。 */
    public static double holidayFactor(LocalDate date) {
        String ymd = date.format(YMD);
        if (SPRING_FESTIVAL.containsKey(ymd)) {
            return SPRING_FESTIVAL.get(ymd);
        }
        String md = date.format(MD);
        return HOLIDAY_FACTORS.getOrDefault(md, 1.0);
    }

    /** 返回该日因子来源备注（用于图表 tooltip），无则空串。 */
    public static String holidayNote(LocalDate date) {
        String ymd = date.format(YMD);
        if (SPRING_FESTIVAL.containsKey(ymd)) {
            return "春节";
        }
        String md = date.format(MD);
        if (FESTIVAL_LABEL.containsKey(md)) {
            return FESTIVAL_LABEL.get(md);
        }
        if (HOLIDAY_FACTORS.containsKey(md)) {
            return "节假日";
        }
        return "";
    }

    /**
     * 默认天气因子：恒为 1.0，不改变预测（毕设环境无气象 API）。
     */
    public static class NoopWeatherFactor implements WeatherFactor {
        @Override
        public double factor(LocalDate date) {
            return 1.0;
        }

        @Override
        public boolean available() {
            return false;
        }
    }

    /**
     * 配置驱动的天气因子（演示「开关 + 因子表」机制）：按 {@code yyyy-MM-dd:系数}
     * 解析的配置表对指定日期生效，其余日期返回 1.0。可用于离线回灌某次极端天气的
     * 实测影响，或作为真实气象 API 实现前的占位。
     */
    public static class ConfigurableWeatherFactor implements WeatherFactor {
        private final Map<String, Double> table = new TreeMap<>();

        public ConfigurableWeatherFactor(String raw) {
            if (raw == null || raw.isBlank()) {
                return;
            }
            for (String pair : raw.split(",")) {
                String[] kv = pair.split(":");
                if (kv.length == 2) {
                    try {
                        table.put(kv[0].trim(), Double.parseDouble(kv[1].trim()));
                    } catch (NumberFormatException ignored) {
                        // 配置项非法则忽略该项
                    }
                }
            }
        }

        @Override
        public double factor(LocalDate date) {
            return table.getOrDefault(date.format(YMD), 1.0);
        }

        @Override
        public boolean available() {
            return true;
        }
    }
}
