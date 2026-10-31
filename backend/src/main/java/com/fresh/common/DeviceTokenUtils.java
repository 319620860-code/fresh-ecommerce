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
 * <p>算法：HMAC-SHA256(签名密钥, scope + ':' + 订单号) 取前 20 位十六进制。
 * 服务端可重算校验、不落库、不外泄密钥；令牌泄露面仅限该订单的配送上报，
 * 且商家重新获取链接即可失效旧链接（同一订单同一 scope 的令牌是稳定的，
 * 因此撤销依赖「换单/结单后不再受理」而非令牌轮换）。</p>
 */
@Component
public class DeviceTokenUtils {

    @Value("${jwt.secret}")
    private String secret;

    public String token(String scope, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal((scope + ":" + data).getBytes(StandardCharsets.UTF_8));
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

    public boolean verify(String scope, String data, String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        String expect = token(scope, data);
        if (token.length() != expect.length()) {
            return false;
        }
        return MessageDigest.isEqual(expect.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }
}
