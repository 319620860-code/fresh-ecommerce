package com.fresh.common;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * JWT 工具类：生成 / 解析 token。
 * token payload 中携带 userId 与 role，供拦截器还原登录上下文。
 */
@Component
public class JwtUtils {

    @Value("${jwt.secret}")
    private String secret;

    @Value("${jwt.expiration}")
    private Long expiration;

    private SecretKey getKey() {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 生成 token
     *
     * <p>除标准 iat（秒级）外，额外写入 {@code iatMs}（毫秒级签发时刻）——
     * 令牌黑名单以毫秒精度比较吊销时刻，秒级 iat 无法区分「同一秒内登出前签发」
     * 与「登出后签发」的新令牌（BUG-21）。旧 token 无此 claim 时回退秒级比较。</p>
     *
     * @param userId   用户 ID
     * @param username 用户名（token subject）
     * @param role     角色：USER / MERCHANT / ADMIN
     */
    public String generateToken(Long userId, String username, String role) {
        return Jwts.builder()
                .setSubject(username)
                .claim("userId", userId)
                .claim("role", role)
                .claim("iatMs", System.currentTimeMillis())
                .setIssuedAt(new Date())
                .setExpiration(new Date(System.currentTimeMillis() + expiration))
                .signWith(getKey(), SignatureAlgorithm.HS256)
                .compact();
    }

    /** 解析 token，过期/篡改抛出异常 */
    public Claims parseToken(String token) {
        return Jwts.parserBuilder()
                .setSigningKey(getKey())
                .build()
                .parseClaimsJws(token)
                .getBody();
    }
}
