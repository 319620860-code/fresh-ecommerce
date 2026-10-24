package com.fresh.common;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 基于 Redis 共享存储的令牌黑名单（多实例部署）。
 *
 * <p>吊销状态经由 {@link RevocationStore} 持久化；本实现只负责「登出 / 禁用」语义与
 * iat 比较，Redis 写入、TTL 与不可用时的本地降级由 {@code RedisRevocationStore} 承载。</p>
 */
@Component
@ConditionalOnProperty(name = "token.blacklist.store", havingValue = "redis")
public class RedisTokenBlacklist implements TokenBlacklist {

    private final RevocationStore store;

    public RedisTokenBlacklist(RevocationStore store) {
        this.store = store;
    }

    @Override
    public void revokeUser(Long userId) {
        if (userId == null) {
            return;
        }
        store.putRevoke(userId, System.currentTimeMillis());
    }

    @Override
    public void clearUser(Long userId) {
        if (userId == null) {
            return;
        }
        store.removeRevoke(userId);
    }

    @Override
    public boolean isRevoked(Long userId, long issuedAtMs) {
        if (userId == null) {
            return false;
        }
        Long t = store.getRevoke(userId);
        if (t == null) {
            return false;
        }
        // 签发时刻（毫秒）早于吊销时刻（毫秒）→ 已被吊销（毫秒精度区分同秒登出重登，BUG-21）
        return issuedAtMs < t;
    }
}
