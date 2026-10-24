package com.fresh.common;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 进程内轻量缓存（TTL + 主动失效）。
 *
 * <p>本项目运行环境未部署 Redis，热点读接口（分类树、热销榜等）用本组件做进程内缓存，
 * 避免每次请求都打数据库；写操作后由业务层调用 {@link #evict(String)} /
 * {@link #evictPrefix(String)} 主动失效，保证数据一致性。</p>
 *
 * <p>接口刻意保持极简（get/evict/evictPrefix），后续如需换成 Redis 或 Caffeine，
 * 只需替换实现类，调用方无需改动。</p>
 */
@Component
public class SimpleCache {

    private static final class Entry {
        private final Object value;
        private final long expireAt;

        private Entry(Object value, long expireAt) {
            this.value = value;
            this.expireAt = expireAt;
        }
    }

    private final Map<String, Entry> store = new ConcurrentHashMap<>();
    private final AtomicLong hitCount = new AtomicLong();
    private final AtomicLong missCount = new AtomicLong();

    /**
     * 读缓存，未命中或已过期则用 loader 装载并写回。
     *
     * @param ttlMillis 过期时间（毫秒）
     */
    @SuppressWarnings("unchecked")
    public <T> T get(String key, long ttlMillis, Supplier<T> loader) {
        long now = System.currentTimeMillis();
        Entry entry = store.get(key);
        if (entry != null && entry.expireAt > now) {
            hitCount.incrementAndGet();
            return (T) entry.value;
        }
        missCount.incrementAndGet();
        T value = loader.get();
        if (value != null) {
            store.put(key, new Entry(value, now + Math.max(ttlMillis, 1)));
        }
        return value;
    }

    /** 失效单个 key */
    public void evict(String key) {
        store.remove(key);
    }

    /** 按前缀批量失效（如商品写操作后清掉所有热销榜缓存） */
    public void evictPrefix(String prefix) {
        store.keySet().removeIf(k -> k.startsWith(prefix));
    }

    /** 清空全部缓存 */
    public void clear() {
        store.clear();
    }

    public int size() {
        return store.size();
    }

    public long getHitCount() {
        return hitCount.get();
    }

    public long getMissCount() {
        return missCount.get();
    }
}
