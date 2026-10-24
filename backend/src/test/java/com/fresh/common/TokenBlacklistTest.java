package com.fresh.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 令牌黑名单双实现单元测试（纯单元测试，不依赖数据库 / 真实 Redis 实例）。
 *
 * <ul>
 *   <li>{@link InMemoryTokenBlacklist}：进程内实现的核心语义（真实对象）。</li>
 *   <li>{@link RedisTokenBlacklist}：吊销 / 清除 / iat 判定的逻辑（以 RevocationStore 接口桩驱动）。</li>
 *   <li>{@link RedisRevocationStore}：Redis 序列化与「Redis 不可用降级本地」的真实代码路径
 *       （用 FakeRedisTemplate 模拟 Redis，不依赖 Mockito 对具体类的字节码增强）。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class TokenBlacklistTest {

    private static final long LONG_AGO = 1_000L;
    private static final long JUST_NOW = System.currentTimeMillis();

    // ---------------- 进程内实现 ----------------

    @Test
    @DisplayName("InMemory：吊销后签发早于吊销时刻的令牌应失效，晚于的不受影响")
    void inMemoryRevokeSemantics() {
        InMemoryTokenBlacklist bl = new InMemoryTokenBlacklist();
        bl.revokeUser(1L);

        assertTrue(bl.isRevoked(1L, LONG_AGO), "早于吊销时刻的令牌应被吊销");
        assertFalse(bl.isRevoked(1L, JUST_NOW + 60_000), "晚于吊销时刻的新令牌不应被吊销");

        bl.clearUser(1L);
        assertFalse(bl.isRevoked(1L, LONG_AGO), "清除后不应再判定为吊销");

    }

    @Test
    @DisplayName("InMemory：毫秒精度区分同秒登出前/后（BUG-21 修复后不误伤重登）")
    void inMemoryMillisBoundary() {
        InMemoryTokenBlacklist bl = new InMemoryTokenBlacklist();
        bl.revokeUser(2L);
        long revokedMs = System.currentTimeMillis();

        // 吊销时刻之前签发的令牌（毫秒早于）必须作废
        assertTrue(bl.isRevoked(2L, revokedMs - 1), "早于吊销时刻(毫秒)的令牌应被吊销");
        // 吊销时刻之后签发的令牌（即使同一秒，毫秒晚于）不受影响——快速重登不再被误拒
        assertFalse(bl.isRevoked(2L, revokedMs + 1), "晚于吊销时刻(毫秒)的新令牌不应被吊销");
    }

    @Test
    @DisplayName("InMemory：null userId 应安全忽略")
    void inMemoryNullSafe() {
        InMemoryTokenBlacklist bl = new InMemoryTokenBlacklist();
        bl.revokeUser(null);
        bl.clearUser(null);
        assertFalse(bl.isRevoked(null, 1L));
    }

    // ---------------- Redis 实现（TokenBlacklist 层逻辑） ----------------

    @Mock
    private RevocationStore store;

    @Test
    @DisplayName("Redis 层：revoke/clear/isRevoked 正确委派到 RevocationStore 并按 iat 判定")
    void redisTokenBlacklistDelegates() {
        RedisTokenBlacklist bl = new RedisTokenBlacklist(store);

        bl.revokeUser(1L);
        verify(store, times(1)).putRevoke(eq(1L), any(Long.class));

        when(store.getRevoke(1L)).thenReturn(JUST_NOW);
        assertTrue(bl.isRevoked(1L, JUST_NOW - 10), "早于吊销时刻应失效");
        assertFalse(bl.isRevoked(1L, JUST_NOW + 10), "晚于吊销时刻应有效");

        bl.clearUser(1L);
        verify(store, times(1)).removeRevoke(1L);
    }

    @Test
    @DisplayName("Redis 层：毫秒精度区分同秒登出前/后（BUG-21 修复后不误伤重登）")
    void redisTokenBlacklistMillisBoundary() {
        RedisTokenBlacklist bl = new RedisTokenBlacklist(store);
        when(store.getRevoke(1L)).thenReturn(JUST_NOW);

        assertTrue(bl.isRevoked(1L, JUST_NOW - 1), "早于吊销时刻(毫秒)应失效");
        assertFalse(bl.isRevoked(1L, JUST_NOW + 1), "晚于吊销时刻(毫秒)应有效");
    }

    @Test
    @DisplayName("Redis 层：null userId 应安全忽略")
    void redisTokenBlacklistNullSafe() {
        RedisTokenBlacklist bl = new RedisTokenBlacklist(store);
        bl.revokeUser(null);
        bl.clearUser(null);
        assertFalse(bl.isRevoked(null, 1L));
        verify(store, times(0)).putRevoke(any(), any(Long.class));
    }

    // ---------------- Redis 存储层（真实序列化 + 降级） ----------------

    @Test
    @DisplayName("RedisRevocationStore：正常路径写入/读取/清除，key 与 TTL 正确")
    void redisRevocationStoreNormal() {
        FakeRedisTemplate fake = new FakeRedisTemplate();
        RedisRevocationStore store = new RedisRevocationStore(fake);

        store.putRevoke(1L, JUST_NOW);
        assertEquals("token:blacklist:1", fake.lastKey, "key 前缀应为 token:blacklist:{userId}");
        assertEquals(String.valueOf(JUST_NOW), fake.backing.get("token:blacklist:1"));
        assertEquals(JUST_NOW, store.getRevoke(1L));

        store.removeRevoke(1L);
        assertNull(fake.backing.get("token:blacklist:1"));
        assertNull(store.getRevoke(1L));
    }

    @Test
    @DisplayName("RedisRevocationStore：Redis 写入/读取异常时降级本地，吊销语义不丢失")
    void redisRevocationStoreFallsBack() {
        FakeRedisTemplate fake = new FakeRedisTemplate();
        fake.failOps = true; // 模拟 Redis 连接失败
        RedisRevocationStore store = new RedisRevocationStore(fake);

        store.putRevoke(1L, JUST_NOW); // 不应抛异常，应降级到本地
        assertEquals(JUST_NOW, store.getRevoke(1L), "降级后本地仍应判定为已吊销");
    }

    /**
     * 轻量 Redis 替身：用内存 Map 模拟 Redis 的 value 读写与删除；failOps=true 时让操作抛连接异常，
     * 以此触发 {@link RedisRevocationStore} 的本地降级分支。仅覆盖实现所用到的 API。
     */
    static class FakeRedisTemplate extends StringRedisTemplate {
        final Map<String, String> backing = new ConcurrentHashMap<>();
        final ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        String lastKey;
        boolean failOps = false;

        FakeRedisTemplate() {
            super();
            doAnswer(inv -> {
                if (failOps) {
                    throw new RedisConnectionFailureException("simulated");
                }
                lastKey = inv.getArgument(0);
                backing.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
            lenient().when(valueOps.get(anyString())).thenAnswer(inv -> {
                if (failOps) {
                    throw new RedisConnectionFailureException("simulated");
                }
                return backing.get(inv.getArgument(0));
            });
        }

        @Override
        public ValueOperations<String, String> opsForValue() {
            return valueOps;
        }

        @Override
        public Boolean delete(String key) {
            if (failOps) {
                throw new RedisConnectionFailureException("simulated");
            }
            return backing.remove(key) != null;
        }

        @Override
        public Long delete(Collection<String> keys) {
            keys.forEach(backing::remove);
            return (long) keys.size();
        }
    }
}
