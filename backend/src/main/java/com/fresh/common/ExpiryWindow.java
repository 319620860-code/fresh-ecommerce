package com.fresh.common;

import java.time.LocalDate;

/**
 * 临期判定统一口径（D-3）：到期日落在「今天 ~ 今天+3 天」之间即视为临期批次。
 *
 * <p>判定写法与商家端库存提醒 {@code StockScanTask} 完全一致
 * （{@code !expiresAt.isBefore(today) && !expiresAt.isAfter(limit)}），
 * 管理端库存总览直接调用本类，避免再写一份计算导致两边数字对不上。</p>
 */
public final class ExpiryWindow {

    /** 临期窗口天数（含今天，共 4 个自然日） */
    public static final int NEAR_EXPIRY_DAYS = 3;

    private ExpiryWindow() {
    }

    /** 是否临期：到期日非空、未过期、且不超过今天 + 3 天 */
    public static boolean isNearExpiry(LocalDate expiresAt, LocalDate today) {
        if (expiresAt == null) {
            return false;
        }
        return !expiresAt.isBefore(today) && !expiresAt.isAfter(today.plusDays(NEAR_EXPIRY_DAYS));
    }

    /** 距到期天数：负数表示已过期，null 表示无到期日 */
    public static Integer daysLeft(LocalDate expiresAt, LocalDate today) {
        if (expiresAt == null) {
            return null;
        }
        return (int) java.time.temporal.ChronoUnit.DAYS.between(today, expiresAt);
    }
}
