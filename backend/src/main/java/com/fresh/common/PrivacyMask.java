package com.fresh.common;

/**
 * 隐私脱敏纯函数：后台列表默认只展示脱敏值，明文必须走单独动作并写审计。
 *
 * <p>规则与 Mock {@code lib/util.js} 的 maskName / maskPhone / maskAddress 完全同口径：
 * 姓名留姓氏、手机留前三后四（过短原样返回）、地址只到区县。</p>
 */
public final class PrivacyMask {

    private PrivacyMask() {
    }

    /** 姓名：张三 → 张*；张三丰 → 张**；单字原样 */
    public static String maskName(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        String s = name.trim();
        if (s.length() <= 1) {
            return s;
        }
        int stars = Math.min(2, s.length() - 1);
        return s.charAt(0) + "*".repeat(stars);
    }

    /** 手机：13800001234 → 138****1234；长度不足 7 位时原样返回（与 Mock 一致） */
    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return "";
        }
        String s = phone.trim();
        if (s.length() < 7) {
            return s;
        }
        return s.substring(0, 3) + "****" + s.substring(s.length() - 4);
    }

    /** 地址：只到区县（首个「区/县」），无法识别时取前 10 个字符，末尾统一 *** */
    public static String maskAddress(String address) {
        if (address == null || address.isBlank()) {
            return "";
        }
        String s = address.trim();
        int end = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '区' || c == '县') {
                end = i + 1;
                break;
            }
        }
        if (end <= 0) {
            end = Math.min(10, s.length());
        }
        return s.substring(0, end) + "***";
    }
}
