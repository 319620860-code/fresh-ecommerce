package com.fresh.common;

/**
 * 日志脱敏工具：写入日志前统一过一遍，避免手机号、邮箱、验证码等 PII 落盘。
 *
 * <p>只用于「日志/错误信息」场景；接口响应体的脱敏仍由各接口自己决定口径。</p>
 */
public final class PiiMask {

    private PiiMask() {
    }

    /** 手机号：保留前 3 后 4，中间打码（138****0001）；长度不足或为空时整体打码。 */
    public static String phone(String phone) {
        if (phone == null || phone.isBlank()) {
            return "***";
        }
        String v = phone.trim();
        if (v.length() < 11) {
            return v.length() <= 4 ? "***" : v.substring(0, 2) + "***";
        }
        return v.substring(0, 3) + "****" + v.substring(v.length() - 4);
    }

    /** 邮箱：保留首字符与域名（u***@example.com）。 */
    public static String email(String email) {
        if (email == null || email.isBlank()) {
            return "***";
        }
        int at = email.indexOf('@');
        if (at <= 0 || at == email.length() - 1) {
            return "***";
        }
        return email.charAt(0) + "***" + email.substring(at);
    }

    /** 验证码/一次性口令：任何情况下都不落盘，日志里只留占位符。 */
    public static String secret() {
        return "***";
    }
}
