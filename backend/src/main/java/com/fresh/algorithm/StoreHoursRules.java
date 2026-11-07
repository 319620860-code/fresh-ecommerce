package com.fresh.algorithm;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * 营业时段规则（纯函数，无数据库依赖）。
 *
 * <p>线上配送时段（business_start/business_end）与线下到店时段（offline_start/offline_end）
 * 独立表达：线下为空时必须返回「以门店公告为准」，不得回退复用线上时段。</p>
 */
public final class StoreHoursRules {

    /** 线下时段未配置时的对外文案 */
    public static final String NOTICE_UNKNOWN = "以门店公告为准";

    /** 到店营业状态：营业中 */
    public static final String OPEN = "OPEN";
    /** 到店营业状态：已打烊 */
    public static final String CLOSED = "CLOSED";
    /** 到店营业状态：未配置时段，无法判定 */
    public static final String UNKNOWN = "UNKNOWN";

    public static final String ERROR_PAIR = "线下营业时段需同时填写开始与结束时间，或整体留空";
    public static final String ERROR_ORDER = "线下营业开始时间需早于结束时间";

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private StoreHoursRules() {
    }

    /**
     * 线下时段校时：整体留空合法；只填一半、开始晚于结束均非法。
     *
     * @return null 表示合法，否则返回可直接展示的错误文案
     */
    public static String validationError(LocalTime start, LocalTime end) {
        if (start == null && end == null) {
            return null;
        }
        if (start == null || end == null) {
            return ERROR_PAIR;
        }
        if (!start.isBefore(end)) {
            return ERROR_ORDER;
        }
        return null;
    }

    /** 时段是否完整配置 */
    public static boolean isComplete(LocalTime start, LocalTime end) {
        return start != null && end != null;
    }

    /**
     * 时段对外文案：完整时 HH:mm–HH:mm；否则固定返回「以门店公告为准」。
     * 线下调用方不得传入线上时段替代。
     */
    public static String hoursText(LocalTime start, LocalTime end) {
        if (!isComplete(start, end)) {
            return NOTICE_UNKNOWN;
        }
        return start.format(HH_MM) + "–" + end.format(HH_MM);
    }

    /**
     * 当前是否处于该时段内。
     *
     * <p>未配置返回 UNKNOWN；兼容历史跨零点数据（end 不晚于 start 时按跨零点判断）。</p>
     */
    public static String openStatus(LocalTime start, LocalTime end, LocalTime now) {
        if (!isComplete(start, end) || now == null) {
            return UNKNOWN;
        }
        if (!end.isAfter(start)) {
            // 跨零点：如 22:00–02:00，now >= 22:00 或 now < 02:00 都属于营业中
            return (!now.isBefore(start) || now.isBefore(end)) ? OPEN : CLOSED;
        }
        return (!now.isBefore(start) && now.isBefore(end)) ? OPEN : CLOSED;
    }
}
