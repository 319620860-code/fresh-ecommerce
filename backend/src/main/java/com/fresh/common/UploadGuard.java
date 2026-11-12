package com.fresh.common;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 上传频控：单账号在滑动窗口内限制次数（与镜像站 guardUpload 同口径）。
 *
 * <p>默认 60 秒 20 次，可按 scope 单独覆盖：</p>
 * <pre>
 * upload.guard.limit: 20              # 未单独配置的场景
 * upload.guard.window-ms: 60000
 * upload.guard.scope-overrides.product-image-enhance: 12   # 一键修图，约 5 秒一张
 * </pre>
 *
 * <p>进程内滑动窗口，单机演示量级足够；多实例部署时应改为 Redis 计数。</p>
 */
@Component
public class UploadGuard {

    /** 默认窗口内允许次数（未单独配置的 scope） */
    @Value("${upload.guard.limit:20}")
    private int defaultLimit;
    /** 滑动窗口长度（毫秒） */
    @Value("${upload.guard.window-ms:60000}")
    private long windowMs;

    @Autowired
    private Environment environment;

    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    /** scope → 该场景的窗口内次数上限（配置只读一次，避免每次请求解析） */
    private final Map<String, Integer> limitCache = new ConcurrentHashMap<>();

    /**
     * @param userId 当前登录用户；为空（理论上不会发生）时放行，由鉴权层兜底
     * @param scope  上传类型，便于分开统计与单独限流
     * @return true=放行，false=超频
     */
    public boolean allow(Long userId, String scope) {
        if (userId == null) {
            return true;
        }
        Window window = windows.computeIfAbsent(scope + ":" + userId, key -> new Window());
        int limit = limitOf(scope);
        synchronized (window) {
            long now = System.currentTimeMillis();
            if (now - window.start >= windowMs) {
                window.start = now;
                window.count = 0;
            }
            if (window.count >= limit) {
                return false;
            }
            window.count++;
            return true;
        }
    }

    private int limitOf(String scope) {
        return limitCache.computeIfAbsent(scope, key -> environment.getProperty(
                "upload.guard.scope-overrides." + key, Integer.class, defaultLimit));
    }

    private static final class Window {
        private long start = System.currentTimeMillis();
        private int count;
    }
}
