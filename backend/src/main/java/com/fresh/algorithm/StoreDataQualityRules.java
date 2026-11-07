package com.fresh.algorithm;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 门店主数据质量规则（纯函数，无数据库依赖）。
 *
 * <p>首批 5 条规则，对应竞品实测暴露的坑：
 * <ul>
 *   <li>{@code COORD_MISSING} 坐标任一为空；</li>
 *   <li>{@code COORD_SWAPPED} 交换后落在合法范围，且原值越界或明显反常（七鲜 71/71）；</li>
 *   <li>{@code COORD_OUT_OF_RANGE} 纬度不在 [-90,90] 或经度不在 [-180,180]；</li>
 *   <li>{@code HOURS_EMPTY} 开启半小时达但营业时段为空（七鲜快手产业园店）；</li>
 *   <li>{@code RADIUS_MISSING} 开启半小时达但配送半径为空或 ≤0。</li>
 * </ul>
 * 互换判定只对国内门店做「明显反常」启发：中国纬度约 3~54、经度约 73~136，
 * 原值纬度落在经度带内、经度落在纬度带内时视为互换，避免把成都正确坐标误判。</p>
 */
public final class StoreDataQualityRules {

    public static final String COORD_MISSING = "COORD_MISSING";
    public static final String COORD_SWAPPED = "COORD_SWAPPED";
    public static final String COORD_OUT_OF_RANGE = "COORD_OUT_OF_RANGE";
    public static final String HOURS_EMPTY = "HOURS_EMPTY";
    public static final String RADIUS_MISSING = "RADIUS_MISSING";

    public static final String SEVERITY_BLOCK = "BLOCK";
    public static final String SEVERITY_WARN = "WARN";

    /** 全部规则码（固定顺序，便于落库与展示） */
    public static final List<String> CODES = List.of(
            COORD_MISSING, COORD_SWAPPED, COORD_OUT_OF_RANGE, HOURS_EMPTY, RADIUS_MISSING);

    private static final BigDecimal LAT_MIN = new BigDecimal("-90");
    private static final BigDecimal LAT_MAX = new BigDecimal("90");
    private static final BigDecimal LNG_MIN = new BigDecimal("-180");
    private static final BigDecimal LNG_MAX = new BigDecimal("180");
    private static final BigDecimal CN_LAT_MIN = new BigDecimal("3");
    private static final BigDecimal CN_LAT_MAX = new BigDecimal("54");
    private static final BigDecimal CN_LNG_MIN = new BigDecimal("73");
    private static final BigDecimal CN_LNG_MAX = new BigDecimal("136");

    private StoreDataQualityRules() {
    }

    /** 单条规则命中结果 */
    public record Issue(String code, String severity, String detail) {
    }

    /**
     * 一次校验结果。
     *
     * @param coordStatus      OK/SWAPPED/MISSING/OUT_OF_RANGE
     * @param latitude         纠正后的纬度（未纠正时等于入参）
     * @param longitude        纠正后的经度
     * @param coordCorrected   是否发生了经纬度自动对调
     * @param issues           命中的规则
     */
    public record Outcome(String coordStatus, BigDecimal latitude, BigDecimal longitude,
                          boolean coordCorrected, List<Issue> issues) {

        public boolean hasBlocking() {
            return issues.stream().anyMatch(i -> SEVERITY_BLOCK.equals(i.severity()));
        }

        /** 阻断项摘要，用于审核接口直接回传平台页 */
        public String blockingText() {
            return issues.stream()
                    .filter(i -> SEVERITY_BLOCK.equals(i.severity()))
                    .map(i -> i.code() + "(" + i.detail() + ")")
                    .reduce((a, b) -> a + "；" + b)
                    .orElse("");
        }
    }

    public static Outcome evaluate(BigDecimal latitude, BigDecimal longitude,
                                   Integer halfHourEnabled,
                                   LocalTime businessStart, LocalTime businessEnd,
                                   BigDecimal deliveryRadiusKm) {
        List<Issue> issues = new ArrayList<>(5);
        String coordStatus;

        if (latitude == null || longitude == null) {
            coordStatus = "MISSING";
            issues.add(new Issue(COORD_MISSING, SEVERITY_BLOCK,
                    "经纬度缺失：latitude=" + text(latitude) + ", longitude=" + text(longitude)));
        } else if (shouldSwap(latitude, longitude)) {
            // 自动纠正：交换后即合法，坐标写到纠正后的值
            BigDecimal fixedLat = longitude;
            BigDecimal fixedLng = latitude;
            coordStatus = "SWAPPED";
            issues.add(new Issue(COORD_SWAPPED, SEVERITY_WARN,
                    "经纬度疑似互换，已自动对调：(" + text(latitude) + ", " + text(longitude)
                            + ") → (" + text(fixedLat) + ", " + text(fixedLng) + ")"));
            latitude = fixedLat;
            longitude = fixedLng;
        } else if (!validLat(latitude) || !validLng(longitude)) {
            coordStatus = "OUT_OF_RANGE";
            issues.add(new Issue(COORD_OUT_OF_RANGE, SEVERITY_BLOCK,
                    "坐标越界：latitude=" + text(latitude) + "（允许 -90~90）, longitude="
                            + text(longitude) + "（允许 -180~180）"));
        } else {
            coordStatus = "OK";
        }

        boolean halfHour = Integer.valueOf(1).equals(halfHourEnabled);
        if (halfHour && (businessStart == null || businessEnd == null)) {
            issues.add(new Issue(HOURS_EMPTY, SEVERITY_BLOCK,
                    "已开启半小时达但营业时段为空：business_start=" + businessStart
                            + ", business_end=" + businessEnd));
        }
        if (halfHour && (deliveryRadiusKm == null || deliveryRadiusKm.compareTo(BigDecimal.ZERO) <= 0)) {
            issues.add(new Issue(RADIUS_MISSING, SEVERITY_BLOCK,
                    "已开启半小时达但配送半径为空或 ≤0：delivery_radius_km=" + text(deliveryRadiusKm)));
        }
        return new Outcome(coordStatus, latitude, longitude, "SWAPPED".equals(coordStatus), List.copyOf(issues));
    }

    /**
     * 互换判定：交换后必须都合法，且原值越界或呈「纬度像经度、经度像纬度」的明显反常。
     */
    private static boolean shouldSwap(BigDecimal lat, BigDecimal lng) {
        boolean swappedValid = validLat(lng) && validLng(lat);
        if (!swappedValid) {
            return false;
        }
        if (!validLat(lat) || !validLng(lng)) {
            return true;
        }
        // 两者都合法但明显反常：原纬度落在国内经度带，原经度落在国内纬度带
        return !inChinaLat(lat) && inChinaLat(lng) && inChinaLng(lat) && inChinaLng(lng);
    }

    private static boolean validLat(BigDecimal v) {
        return v != null && v.compareTo(LAT_MIN) >= 0 && v.compareTo(LAT_MAX) <= 0;
    }

    private static boolean validLng(BigDecimal v) {
        return v != null && v.compareTo(LNG_MIN) >= 0 && v.compareTo(LNG_MAX) <= 0;
    }

    private static boolean inChinaLat(BigDecimal v) {
        return v != null && v.compareTo(CN_LAT_MIN) >= 0 && v.compareTo(CN_LAT_MAX) <= 0;
    }

    private static boolean inChinaLng(BigDecimal v) {
        return v != null && v.compareTo(CN_LNG_MIN) >= 0 && v.compareTo(CN_LNG_MAX) <= 0;
    }

    private static String text(BigDecimal v) {
        return v == null ? "null" : v.setScale(Math.min(v.scale(), 6), RoundingMode.HALF_UP).toPlainString();
    }
}
