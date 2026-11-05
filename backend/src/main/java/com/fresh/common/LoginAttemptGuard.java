package com.fresh.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 密码登录防撞库（H4）：失败计数与短信通道解耦。
 *
 * <p>历史实现把「失败计数 + 图形码」整段放在 {@code if (!mock)} 里，默认 {@code sms.provider=mock}
 * 的部署等于完全不设防，管理员账号也可被无限撞库。现在计数与锁定始终按
 * <b>账号 + 来源 IP</b> 两个维度生效，与短信通道无关；{@code mock} 只保留它的正当作用——
 * 演示环境不强制图形码（前端拿不到图形码输入框，强制会让演示无法登录）。</p>
 *
 * <p>三级处置：</p>
 * <ul>
 *   <li>连续失败达到 {@code captcha-threshold}（默认 3）：真实短信通道要求图形码，仍可继续尝试；</li>
 *   <li>连续失败达到 {@code lock-threshold}（默认 10）：直接拒绝登录 {@code lock-minutes}（默认 15），
 *       与短信通道无关，mock 模式同样生效；</li>
 *   <li>{@code fail-window-minutes}（默认 30）内无新失败则计数自动过期，不用等登录成功才清零。</li>
 * </ul>
 *
 * <p>存储沿用现有机制（进程内 {@link ConcurrentHashMap}，无需外部依赖，数据库不可用时依然生效）：
 * 多实例部署时各实例独立计数，横向扩容后需迁移到 Redis；单实例下即为完整的防撞库闭环。</p>
 */
@Component
public class LoginAttemptGuard {

    /** 连续失败达到该值后要求图形验证码（真实短信通道生效） */
    private final int captchaThreshold;
    /** 连续失败达到该值后锁定登录 */
    private final int lockThreshold;
    /** 锁定时长 */
    private final long lockMs;
    /** 失败计数有效期：超过该时长没有新失败则视为过期 */
    private final long windowMs;
    /** 单维度最多保留的计数条目，防随机账号刷爆内存 */
    private final int maxEntries;

    private final Map<String, Counter> byAccount = new ConcurrentHashMap<>();
    private final Map<String, Counter> byIp = new ConcurrentHashMap<>();

    public LoginAttemptGuard(
            @Value("${security.login.captcha-threshold:3}") int captchaThreshold,
            @Value("${security.login.lock-threshold:10}") int lockThreshold,
            @Value("${security.login.lock-minutes:15}") long lockMinutes,
            @Value("${security.login.fail-window-minutes:30}") long windowMinutes,
            @Value("${security.login.max-entries:10000}") int maxEntries) {
        this.captchaThreshold = Math.max(1, captchaThreshold);
        this.lockThreshold = Math.max(this.captchaThreshold, lockThreshold);
        this.lockMs = Math.max(1, lockMinutes) * 60_000L;
        this.windowMs = Math.max(1, windowMinutes) * 60_000L;
        this.maxEntries = Math.max(16, maxEntries);
    }

    private static final class Counter {
        private int count;
        private long lastAt;
        private long lockedUntil;
    }

    /** 记录一次密码登录失败（账号与 IP 各记一份） */
    public void recordFailure(String account, String ip) {
        bump(byAccount, normalizeAccount(account));
        bump(byIp, normalizeIp(ip));
    }

    /** 登录成功：两个维度一起清零 */
    public void clear(String account, String ip) {
        String a = normalizeAccount(account);
        if (!a.isEmpty()) {
            byAccount.remove(a);
        }
        String i = normalizeIp(ip);
        if (!i.isEmpty()) {
            byIp.remove(i);
        }
    }

    /** 当前是否处于锁定期，返回剩余秒数（0 表示未锁定） */
    public long lockedSeconds(String account, String ip) {
        long now = System.currentTimeMillis();
        long left = Math.max(remaining(byAccount, normalizeAccount(account), now),
                remaining(byIp, normalizeIp(ip), now));
        return left <= 0 ? 0 : (left + 999) / 1000;
    }

    /** 连续失败是否已达到要求图形码的阈值（两个维度任一命中即可） */
    public boolean captchaRequired(String account, String ip) {
        long now = System.currentTimeMillis();
        return countOf(byAccount, normalizeAccount(account), now) >= captchaThreshold
                || countOf(byIp, normalizeIp(ip), now) >= captchaThreshold;
    }

    private void bump(Map<String, Counter> map, String key) {
        if (key.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        Counter c = map.computeIfAbsent(key, k -> new Counter());
        synchronized (c) {
            if (now - c.lastAt > windowMs && c.lockedUntil <= now) {
                c.count = 0;
                c.lockedUntil = 0;
            }
            c.count++;
            c.lastAt = now;
            if (c.count >= lockThreshold) {
                c.lockedUntil = now + lockMs;
            }
        }
        if (map.size() > maxEntries) {
            cleanup();
        }
    }

    private long remaining(Map<String, Counter> map, String key, long now) {
        if (key.isEmpty()) {
            return 0;
        }
        Counter c = map.get(key);
        if (c == null) {
            return 0;
        }
        synchronized (c) {
            if (c.lockedUntil > now) {
                return c.lockedUntil - now;
            }
            // 锁定到期即重新给一段完整的失败额度，避免解锁后一次手误再次锁定
            if (c.lockedUntil > 0) {
                c.lockedUntil = 0;
                c.count = 0;
            }
            return 0;
        }
    }

    private int countOf(Map<String, Counter> map, String key, long now) {
        if (key.isEmpty()) {
            return 0;
        }
        Counter c = map.get(key);
        if (c == null) {
            return 0;
        }
        synchronized (c) {
            if (now - c.lastAt > windowMs) {
                c.count = 0;
                return 0;
            }
            return c.count;
        }
    }

    /** 定时清理过期条目：无锁定期且窗口内无新失败即回收 */
    @Scheduled(fixedDelay = 600_000)
    public void cleanup() {
        long now = System.currentTimeMillis();
        purge(byAccount, now);
        purge(byIp, now);
    }

    private void purge(Map<String, Counter> map, long now) {
        map.entrySet().removeIf(e -> {
            Counter c = e.getValue();
            synchronized (c) {
                return c.lockedUntil <= now && now - c.lastAt > windowMs;
            }
        });
        if (map.size() > maxEntries) {
            // 极端刷量（随机账号）下保内存不保计数：清空后重新累计
            map.clear();
        }
    }

    private static String normalizeAccount(String account) {
        return account == null ? "" : account.trim();
    }

    private static String normalizeIp(String ip) {
        return ip == null ? "" : ip.trim();
    }
}
