package com.fresh.common;

import com.fresh.entity.Supplier;

import java.time.LocalDate;

/**
 * 供应商资质口径（档案页展示、定时扫描、采购入库准入共用同一套判定）。
 *
 * <p>状态口径：</p>
 * <ul>
 *   <li>UNVERIFIED：未录入资质，或资质不完整（允许采购，但提示待完善）；</li>
 *   <li>VERIFIED：信用代码 + 营业执照 + 食品经营许可证均齐全，且均未过期；</li>
 *   <li>EXPIRED：任一证件到期日早于今天（禁止采购入库，直到更新资质）。</li>
 * </ul>
 */
public final class SupplierQualification {

    public static final String UNVERIFIED = "UNVERIFIED";
    public static final String VERIFIED = "VERIFIED";
    public static final String EXPIRED = "EXPIRED";

    private SupplierQualification() {
    }

    public static String statusOf(Supplier s, LocalDate today) {
        if (s == null) {
            return UNVERIFIED;
        }
        boolean anyInfo = hasText(s.getCreditCode()) || hasText(s.getLicenseNo())
                || hasText(s.getFoodLicenseNo()) || s.getLicenseExpiry() != null
                || s.getFoodLicenseExpiry() != null;
        if (!anyInfo) {
            return UNVERIFIED;
        }
        if (expired(s.getLicenseExpiry(), today) || expired(s.getFoodLicenseExpiry(), today)) {
            return EXPIRED;
        }
        boolean complete = hasText(s.getCreditCode()) && hasText(s.getLicenseNo())
                && hasText(s.getFoodLicenseNo());
        return complete ? VERIFIED : UNVERIFIED;
    }

    /** 到期日早于今天才算过期（到期当天仍在有效期内） */
    public static boolean expired(LocalDate expiry, LocalDate today) {
        return expiry != null && expiry.isBefore(today);
    }

    public static boolean hasExpired(Supplier s, LocalDate today) {
        return s != null && (expired(s.getLicenseExpiry(), today) || expired(s.getFoodLicenseExpiry(), today));
    }

    /** 最早到期日（用于提示/通知文案），均未填时返回 null */
    public static LocalDate earliestExpiry(Supplier s) {
        if (s == null) {
            return null;
        }
        LocalDate a = s.getLicenseExpiry();
        LocalDate b = s.getFoodLicenseExpiry();
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.isBefore(b) ? a : b;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
