package com.fresh.service;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 本地验证码存储（发送通道无关的公共逻辑）：
 * 验证码 5 分钟有效、一次性使用、连续错误 5 次作废（防暴力破解）。
 * 供 Mock 与真实短信通道共用。
 */
@Component
public class SmsCodeStore {

    private static class Code {
        final String code;
        final long expireAt;
        int attempts = 0;
        Code(String code, long expireAt) { this.code = code; this.expireAt = expireAt; }
    }

    private final Map<String, Code> store = new ConcurrentHashMap<>();
    private static final long TTL_MILLIS = 5 * 60 * 1000L;
    private static final int MAX_ATTEMPTS = 5;

    /** 生成并暂存新验证码，返回验证码明文（供发送通道使用） */
    public String newCode(String phone, String scene) {
        String code = String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
        store.put(key(scene, phone), new Code(code, System.currentTimeMillis() + TTL_MILLIS));
        return code;
    }

    public boolean check(String phone, String scene, String code) {
        Code c = store.get(key(scene, phone));
        if (c == null) {
            return false;
        }
        if (System.currentTimeMillis() > c.expireAt) {
            store.remove(key(scene, phone));
            return false;
        }
        if (!c.code.equals(code)) {
            if (++c.attempts >= MAX_ATTEMPTS) {
                store.remove(key(scene, phone));
            }
            return false;
        }
        return true;
    }

    public boolean consume(String phone, String scene, String code) {
        if (!check(phone, scene, code)) {
            return false;
        }
        store.remove(key(scene, phone));
        return true;
    }

    private String key(String scene, String phone) {
        return scene + ":" + phone;
    }
}
