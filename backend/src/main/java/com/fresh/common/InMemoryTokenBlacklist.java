package com.fresh.common;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内令牌黑名单（默认实现，单实例 / 中小并发）。
 *
 * <p>多实例部署时各实例吊销状态不共享，需将 {@code token.blacklist.store} 切换为 {@code redis}。</p>
 */
@Component
@ConditionalOnProperty(name = "token.blacklist.store", havingValue = "memory", matchIfMissing = true)
public class InMemoryTokenBlacklist implements TokenBlacklist {

    /** userId -> 吊销时刻（epoch 毫秒，与 JWT iatMs 同精度）。仅记录「需要让旧令牌全部失效」的用户。 */
    private final Map<Long, Long> revokedSince = new ConcurrentHashMap<>();

    @Override
    public void revokeUser(Long userId) {
        if (userId == null) {
            return;
        }
        revokedSince.put(userId, System.currentTimeMillis());
    }

    @Override
    public void clearUser(Long userId) {
        if (userId == null) {
            return;
        }
        revokedSince.remove(userId);
    }

    @Override
    public boolean isRevoked(Long userId, long issuedAtMs) {
        if (userId == null) {
            return false;
        }
        Long t = revokedSince.get(userId);
        if (t == null) {
            return false;
        }
        // 签发时刻（毫秒）早于吊销时刻（毫秒）→ 已被吊销。
        // 毫秒精度下「登出前签发」与「登出后签发」严格可区分，同秒登出重登不再误伤（BUG-21）。
        return issuedAtMs < t;
    }
}
