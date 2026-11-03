package com.fresh.common;

import java.util.regex.Pattern;

/**
 * 站外投放渠道上下文：当前请求线程内的渠道标记（来自请求头 {@code X-Traffic-Source}）。
 *
 * <p>为什么用 ThreadLocal 而不是给下单方法加参数：建单在 Java 侧只有一个真源
 * （{@code OrderServiceImpl#createFromLines} 的 10 参重载），但购物车结算、立即购买、
 * 秒杀、预售、盲盒四条流都汇到它，其中三条走的是 4/6/8 参薄壳。加参数要动 4 个签名 +
 * 3 个薄壳 + 4 个控制器入参，漏一条流就出现「有的单有渠道、有的单没有」的半截口径；
 * 沿用 {@link UserContext} 已有的请求上下文姿势，一处取、一处落。</p>
 */
public final class TrafficSourceContext {

    private static final ThreadLocal<String> SRC = new ThreadLocal<>();

    /** 白名单：只放可读的渠道短码。这个值会落库并在商家后台表格里出现，宁可丢一条归因也不存一段脚本 */
    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9_-]{1,48}$");

    private TrafficSourceContext() {
    }

    public static String get() {
        return SRC.get();
    }

    public static void set(String raw) {
        String v = sanitize(raw);
        if (v == null) {
            SRC.remove();
        } else {
            SRC.set(v);
        }
    }

    public static void clear() {
        SRC.remove();
    }

    /** 清洗外部传入的渠道标记：非法/超长/空串一律归 null（null=自然流量或历史单） */
    public static String sanitize(String raw) {
        if (raw == null) return null;
        String v = raw.trim();
        return v.isEmpty() || !VALID.matcher(v).matches() ? null : v;
    }
}
