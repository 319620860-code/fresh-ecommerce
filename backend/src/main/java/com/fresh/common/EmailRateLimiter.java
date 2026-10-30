package com.fresh.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 邮箱验证码发送频控：同一邮箱 30 秒 1 条、每日最多 20 条。
 * 与 {@link SmsRateLimiter} 同口径，键为归一化邮箱。
 */
@Component
public class EmailRateLimiter {

    private static final long DAY_MS = 24L * 3600 * 1000;

    private final long windowMs;
    private final int dailyMax;

    private final ConcurrentHashMap<String, Long> lastSentAt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, int[]> dailyCount = new ConcurrentHashMap<>();

    public EmailRateLimiter(
            @Value("${email.ratelimit.window-seconds:30}") long windowSeconds,
            @Value("${email.ratelimit.daily-max:20}") int dailyMax) {
        this.windowMs = windowSeconds * 1000L;
        this.dailyMax = dailyMax;
    }

    /** @return null 表示允许；否则为拒绝原因 */
    public String tryAcquire(String email) {
        String key = email == null ? "" : email.trim().toLowerCase(java.util.Locale.ROOT);
        long now = System.currentTimeMillis();

        Long prev = lastSentAt.get(key);
        if (prev != null && now - prev < windowMs) {
            long wait = (windowMs - (now - prev) + 999) / 1000;
            return "发送过于频繁，请 " + Math.max(1, wait) + " 秒后再试";
        }

        int day = (int) (now / DAY_MS);
        int[] bucket = dailyCount.computeIfAbsent(key, k -> new int[]{day, 0});
        boolean allowed;
        synchronized (bucket) {
            if (bucket[0] != day) {
                bucket[0] = day;
                bucket[1] = 0;
            }
            if (bucket[1] >= dailyMax) {
                allowed = false;
            } else {
                bucket[1]++;
                allowed = true;
            }
        }
        if (!allowed) {
            return "该邮箱今日验证码发送次数已达上限，请明天再试";
        }
        lastSentAt.put(key, now);
        return null;
    }

    @Scheduled(fixedDelay = 3600000)
    public void cleanup() {
        long now = System.currentTimeMillis();
        int day = (int) (now / DAY_MS);
        lastSentAt.entrySet().removeIf(e -> now - e.getValue() > DAY_MS);
        dailyCount.entrySet().removeIf(e -> e.getValue()[0] != day);
    }
}
