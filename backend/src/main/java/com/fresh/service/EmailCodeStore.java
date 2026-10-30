package com.fresh.service;

import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 邮箱验证码存储：5 分钟有效、一次性使用、连续错误 5 次作废。
 * 键使用「场景 + 归一化邮箱」，避免大小写/首尾空格造成同一邮箱多份验证码。
 */
@Component
public class EmailCodeStore {

    private static class Code {
        final String code;
        final long expireAt;
        int attempts = 0;

        Code(String code, long expireAt) {
            this.code = code;
            this.expireAt = expireAt;
        }
    }

    private final Map<String, Code> store = new ConcurrentHashMap<>();
    private static final long TTL_MILLIS = 5 * 60 * 1000L;
    private static final int MAX_ATTEMPTS = 5;

    public String newCode(String email, String scene) {
        String code = String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
        store.put(key(scene, email), new Code(code, System.currentTimeMillis() + TTL_MILLIS));
        return code;
    }

    public boolean check(String email, String scene, String code) {
        String key = key(scene, email);
        Code c = store.get(key);
        if (c == null) {
            return false;
        }
        if (System.currentTimeMillis() > c.expireAt) {
            store.remove(key);
            return false;
        }
        if (!c.code.equals(code == null ? null : code.trim())) {
            if (++c.attempts >= MAX_ATTEMPTS) {
                store.remove(key);
            }
            return false;
        }
        return true;
    }

    public boolean consume(String email, String scene, String code) {
        if (!check(email, scene, code)) {
            return false;
        }
        store.remove(key(scene, email));
        return true;
    }

    private String key(String scene, String email) {
        return (scene == null ? "" : scene.trim().toUpperCase(Locale.ROOT))
                + ":" + normalize(email);
    }

    static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }
}
