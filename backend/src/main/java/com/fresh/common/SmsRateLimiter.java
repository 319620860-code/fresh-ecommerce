package com.fresh.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 短信验证码发送频控（P1-1）：
 * <ul>
 *   <li>同一手机号 {@code windowSeconds} 秒内最多发 1 条（防连点/轰炸）；</li>
 *   <li>同一手机号每日最多 {@code dailyMax} 条（按自然日归零）；</li>
 *   <li>进程内实现，带定时 + 惰性淘汰，长期运行不增长。</li>
 * </ul>
 * 演示（mock）模式同样生效但阈值宽松；多实例水平扩容需迁移 Redis（见审计报告 P1-2）。
 */
@Component
public class SmsRateLimiter {

    private static final long DAY_MS = 24L * 3600 * 1000;

    private final long windowMs;
    private final int dailyMax;

    private final ConcurrentHashMap<String, Long> lastSentAt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, int[]> dailyCount = new ConcurrentHashMap<>(); // phone -> [dayIndex, count]

    public SmsRateLimiter(
            @Value("${sms.ratelimit.window-seconds:30}") long windowSeconds,
            @Value("${sms.ratelimit.daily-max:20}") int dailyMax) {
        this.windowMs = windowSeconds * 1000L;
        this.dailyMax = dailyMax;
    }

    /**
     * 尝试获取一次发送许可。
     *
     * @param phone 手机号
     * @return null 表示允许；否则为拒绝原因（可直接提示用户）
     */
    public String tryAcquire(String phone) {
        long now = System.currentTimeMillis();

        Long prev = lastSentAt.get(phone);
        if (prev != null && now - prev < windowMs) {
            long wait = (windowMs - (now - prev) + 999) / 1000;
            return "发送过于频繁，请 " + Math.max(1, wait) + " 秒后再试";
        }

        int day = (int) (now / DAY_MS);
        int[] bucket = dailyCount.computeIfAbsent(phone, k -> new int[]{day, 0});
        boolean allowed;
        synchronized (bucket) {
            if (bucket[0] != day) { // 自然日切换，重置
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
            return "该手机号今日验证码发送次数已达上限，请明天再试";
        }
        lastSentAt.put(phone, now);
        return null;
    }

    /** 定时淘汰：清理超过一天未活跃的手机号记录。 */
    @Scheduled(fixedDelay = 3600000)
    public void cleanup() {
        long now = System.currentTimeMillis();
        int day = (int) (now / DAY_MS);
        lastSentAt.entrySet().removeIf(e -> now - e.getValue() > DAY_MS);
        dailyCount.entrySet().removeIf(e -> e.getValue()[0] != day);
    }
}
