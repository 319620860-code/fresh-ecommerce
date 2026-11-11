package com.fresh.common;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 真实客户端 IP 解析（限流、登录失败计数等 IP 维度防护共用）。
 *
 * <p>历史实现取 {@code X-Forwarded-For} 首段，而 nginx 的 {@code $proxy_add_x_forwarded_for}
 * 是「追加」语义：首段始终是客户端自己发来的值，攻击者每次请求换一个伪造值即可绕开
 * 全部按 IP 的限流与锁定。现在只认 nginx 覆写的 {@code X-Real-IP}
 * （{@code proxy_set_header X-Real-IP $remote_addr} 会覆盖客户端传入值），
 * 并且仅当直连方是本机 / 内网反代时才采信；其余情况一律退化为 {@code RemoteAddr}。</p>
 *
 * <p>取值优先级（仅直连方属于受信网段时才读头部）：</p>
 * <ol>
 *   <li>{@code X-Real-IP}——nginx 场景，{@code proxy_set_header} 会覆盖客户端传入值；</li>
 *   <li>{@code CF-Connecting-IP}——Cloudflare Tunnel 场景：cloudflared 直连本机，
 *       不写 {@code X-Real-IP}，只带 CF 注入的这一个头部；</li>
 *   <li>都没有或值非法时退化为 {@code RemoteAddr}。</li>
 * </ol>
 *
 * <p>{@code X-Forwarded-For} 任何一段都永不采信：nginx 的 {@code $proxy_add_x_forwarded_for}
 * 与 CF 都是「追加」语义，首段始终保留客户端自填值，可任意伪造。两种头部的值都必须是
 * 合法 IPv4/IPv6 字面量（超长、含非法字符一律丢弃并走退化路径）。</p>
 *
 * <p>信任范围可用环境变量 {@code TRUSTED_PROXY_IPS} 追加（逗号分隔的 IP，如
 * {@code 203.0.113.10,10.8.0.2}）。默认信任回环与私有网段：
 * 本机反代与 cloudflared（127.0.0.1/::1/0:0:0:0:0:0:0:1）、Docker 网桥（172.16/12）、
 * 内网（10/8、192.168/16、IPv6 fc00::/7）。该默认值不依赖任何环境变量，空配置下即生效。</p>
 */
public final class ClientIpResolver {

    private static final String HEADER_REAL_IP = "X-Real-IP";
    private static final String HEADER_CF_CONNECTING_IP = "CF-Connecting-IP";

    private static final Pattern IPV4 = Pattern.compile(
            "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$");
    /** 严格 IPv6：仅十六进制分组与压缩写法，不接受端口、字母 g-z、下划线等伪装值。 */
    private static final Pattern IPV6 = Pattern.compile(
            "^(?:"
                    + "(?:[0-9a-fA-F]{1,4}:){7}[0-9a-fA-F]{1,4}"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,7}:"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,6}:[0-9a-fA-F]{1,4}"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,5}(?::[0-9a-fA-F]{1,4}){1,2}"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,4}(?::[0-9a-fA-F]{1,4}){1,3}"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,3}(?::[0-9a-fA-F]{1,4}){1,4}"
                    + "|(?:[0-9a-fA-F]{1,4}:){1,2}(?::[0-9a-fA-F]{1,4}){1,5}"
                    + "|[0-9a-fA-F]{1,4}:(?::[0-9a-fA-F]{1,4}){1,6}"
                    + "|:(?::[0-9a-fA-F]{1,4}){1,7}"
                    + "|::"
                    + ")$");

    private static final Set<String> EXTRA_TRUSTED = parseExtra(
            System.getenv("TRUSTED_PROXY_IPS"));

    private ClientIpResolver() {
    }

    /**
     * 解析真实客户端 IP：可信反代来的请求依次取 X-Real-IP、CF-Connecting-IP，
     * 都不可用时用直连地址；不可信直连一律忽略全部头部。
     */
    public static String resolve(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (!isTrustedProxy(remote)) {
            return normalize(remote);
        }
        String realIp = request.getHeader(HEADER_REAL_IP);
        if (isIpLiteral(realIp)) {
            return normalize(realIp);
        }
        // cloudflared 不写 X-Real-IP，只带 CF 注入的 CF-Connecting-IP（同样只在受信直连时采信）
        String cfIp = request.getHeader(HEADER_CF_CONNECTING_IP);
        if (isIpLiteral(cfIp)) {
            return normalize(cfIp);
        }
        // 两个头都缺失或非法时退化为直连地址；绝不回落到 XFF 任一段
        return normalize(remote);
    }

    private static String normalize(String ip) {
        if (ip == null || ip.isBlank()) {
            return "unknown";
        }
        String v = ip.trim();
        // IPv6 映射写法归一，避免 127.0.0.1 与 ::ffff:127.0.0.1 被算成两个桶
        if (v.startsWith("::ffff:")) {
            v = v.substring("::ffff:".length());
        }
        return v.length() > 45 ? v.substring(0, 45) : v;
    }

    private static boolean isIpLiteral(String value) {
        if (value == null) {
            return false;
        }
        String v = value.trim();
        if (v.isEmpty() || v.length() > 45) {
            return false;
        }
        // IPv4-mapped IPv6 写法按内层 IPv4 校验，与 normalize 的归一化口径一致
        if (v.regionMatches(true, 0, "::ffff:", 0, 7)) {
            v = v.substring(7);
            return IPV4.matcher(v).matches();
        }
        return IPV4.matcher(v).matches() || IPV6.matcher(v).matches();
    }

    private static boolean isTrustedProxy(String remote) {
        if (remote == null || remote.isBlank()) {
            return false;
        }
        String ip = normalize(remote);
        if (EXTRA_TRUSTED.contains(ip)) {
            return true;
        }
        if ("::1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip)) {
            return true;
        }
        if (ip.startsWith("fc") || ip.startsWith("fd")) {
            return true; // IPv6 唯一本地地址 fc00::/7
        }
        if (!IPV4.matcher(ip).matches()) {
            return false;
        }
        if (ip.startsWith("127.") || ip.startsWith("10.") || ip.startsWith("192.168.")) {
            return true;
        }
        if (ip.startsWith("172.")) {
            String[] parts = ip.split("\\.");
            int second = Integer.parseInt(parts[1]);
            return second >= 16 && second <= 31;
        }
        return false;
    }

    private static Set<String> parseExtra(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        return Stream.of(raw.split(","))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }
}
