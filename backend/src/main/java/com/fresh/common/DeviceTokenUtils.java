package com.fresh.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 设备上报令牌：给骑手端 H5、车载温控探针这类「没有账号体系的外设」用。
 *
 * <p>算法：HMAC-SHA256(签名密钥, scope + ':' + 订单号 + ':' + 时间窗) 取前 20 位十六进制。
 * 服务端可重算校验、不落库、不外泄密钥。令牌泄露面仅限该订单的配送上报。</p>
 *
 * <p><b>有效期</b>：历史实现只签 scope+订单号，令牌永久有效——一条转发的链接（含收货地址）
 * 可以无限期被使用。现在把时间窗并入签名，窗口长度由 {@code device.token.ttl-hours}（默认 24h）控制；
 * 校验时同时接受「当前窗口」与「上一窗口」，即令牌最长存活 2×TTL，且不会恰好在边界瞬间失效。
 * 商家重新调用 report-link 即拿到当前窗口的新令牌，等同于续期。</p>
 */
@Component
public class DeviceTokenUtils {

    @Value("${jwt.secret}")
    private String secret;

    /** 令牌时间窗长度（小时）：决定单枚令牌的存活上限（实际最长 2×TTL） */
    @Value("${device.token.ttl-hours:24}")
    private long ttlHours;

    private long windowMs() {
        return Math.max(1, ttlHours) * 3_600_000L;
    }

    private long currentWindow() {
        return System.currentTimeMillis() / windowMs();
    }

    /** 签发（或续期）当前窗口的令牌 */
    public String token(String scope, String data) {
        return sign(scope, data, currentWindow());
    }

    /** 距当前窗口令牌过期还有多少秒（用于把有效期告知调用方） */
    public long expiresInSeconds() {
        long w = windowMs();
        long elapsed = System.currentTimeMillis() % w;
        return Math.max(1, (w - elapsed) / 1000);
    }

    public boolean verify(String scope, String data, String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        long current = currentWindow();
        return matches(scope, data, token, current) || matches(scope, data, token, current - 1);
    }

    private boolean matches(String scope, String data, String token, long window) {
        String expect = sign(scope, data, window);
        if (token.length() != expect.length()) {
            return false;
        }
        return MessageDigest.isEqual(expect.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    private String sign(String scope, String data, long window) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal((scope + ":" + data + ":" + window).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(raw.length * 2);
            for (byte b : raw) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.substring(0, 20);
        } catch (Exception e) {
            throw new BizException("上报令牌生成失败，请联系平台");
        }
    }
}
