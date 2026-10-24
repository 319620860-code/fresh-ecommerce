package com.fresh.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 Redis 的 {@link RevocationStore} 实现（多实例共享）。
 *
 * <p>key = {@code token:blacklist:{userId}}，value = 吊销时刻 epoch 秒，TTL 7 天（远超令牌有效期，
 * 确保任何在飞令牌在过期前都能被正确识别为已吊销）。</p>
 *
 * <p><b>优雅降级：</b>Redis 不可用（连接失败 / 未配置）时，自动降级为进程内 {@code ConcurrentHashMap}，
 * 保证本实例的登出 / 禁用链路不中断；代价是降级期间跨实例共享能力暂时丢失，Redis 恢复后自动回归共享存储。</p>
 */
@Component
@ConditionalOnProperty(name = "token.blacklist.store", havingValue = "redis")
public class RedisRevocationStore implements RevocationStore {

    private static final Logger log = LoggerFactory.getLogger(RedisRevocationStore.class);
    private static final String KEY_PREFIX = "token:blacklist:";
    private static final Duration TTL = Duration.ofDays(7);

    private final StringRedisTemplate redisTemplate;
    /** Redis 不可用时的本地兜底，保证本进程内吊销语义不丢失 */
    private final Map<Long, Long> localFallback = new ConcurrentHashMap<>();

    public RedisRevocationStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void putRevoke(Long userId, long epochMs) {
        try {
            redisTemplate.opsForValue().set(KEY_PREFIX + userId, String.valueOf(epochMs), TTL);
        } catch (DataAccessException e) {
            log.warn("Redis 黑名单写入失败，降级为本地存储 userId={}", userId, e);
            localFallback.put(userId, epochMs);
        }
    }

    @Override
    public Long getRevoke(Long userId) {
        // 优先命中本地兜底（可能来自之前的降级写入）
        Long t = localFallback.get(userId);
        if (t != null) {
            return t;
        }
        try {
            String v = redisTemplate.opsForValue().get(KEY_PREFIX + userId);
            return v == null ? null : Long.parseLong(v);
        } catch (DataAccessException e) {
            log.warn("Redis 黑名单读取失败，使用本地兜底 userId={}", userId, e);
            return null;
        }
    }

    @Override
    public void removeRevoke(Long userId) {
        try {
            redisTemplate.delete(KEY_PREFIX + userId);
        } catch (DataAccessException e) {
            log.warn("Redis 黑名单清除失败，降级为本地存储 userId={}", userId, e);
            localFallback.remove(userId);
        }
    }
}
