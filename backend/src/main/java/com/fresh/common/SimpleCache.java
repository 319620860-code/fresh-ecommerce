package com.fresh.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 进程内轻量缓存（TTL + 容量上限 + 主动失效）。
 *
 * <p>本项目运行环境未部署 Redis，热点读接口（分类树、商品详情、热销榜等）用本组件做进程内缓存，
 * 避免每次请求都打数据库；写操作后由业务层调用 {@link #evict(String)} /
 * {@link #evictPrefix(String)} 主动失效，保证数据一致性。</p>
 *
 * <p>容量治理：条目数超过 {@code cache.max-entries}（默认 2000）时，先清过期条目，
 * 仍超限则按写入顺序淘汰最旧条目；另有定时任务清理「永不再被访问」的过期 key，
 * 避免过期条目长期占用内存。</p>
 */
@Component
public class SimpleCache {

    private static final int DEFAULT_MAX_ENTRIES = 2000;

    @Value("${cache.max-entries:2000}")
    private int maxEntries = DEFAULT_MAX_ENTRIES;

    private static final class Entry {
        private final Object value;
        private final long expireAt;
        private final long seq;

        private Entry(Object value, long expireAt, long seq) {
            this.value = value;
            this.expireAt = expireAt;
            this.seq = seq;
        }
    }

    private final Map<String, Entry> store = new ConcurrentHashMap<>();
    /** 同 key 并发未命中时，只允许一个线程回源，其余线程等待同一份结果（防击穿） */
    private final Map<String, CompletableFuture<Object>> inFlight = new ConcurrentHashMap<>();
    private final AtomicLong seq = new AtomicLong();
    private final AtomicLong hitCount = new AtomicLong();
    private final AtomicLong missCount = new AtomicLong();

    /**
     * 读缓存，未命中或已过期则用 loader 装载并写回。
     *
     * <p>同一 key 的并发未命中只回源一次（single-flight），避免热点 key 过期瞬间大量请求打库；
     * 长 TTL 条目写入时加入最多 10% 的提前抖动，避免批量装载的 key 在同一秒集中过期（防雪崩）。</p>
     *
     * @param ttlMillis 过期时间（毫秒）
     */
    @SuppressWarnings("unchecked")
    public <T> T get(String key, long ttlMillis, Supplier<T> loader) {
        long now = System.currentTimeMillis();
        Entry entry = store.get(key);
        if (entry != null) {
            if (entry.expireAt > now) {
                hitCount.incrementAndGet();
                return (T) entry.value;
            }
            store.remove(key, entry);
        }

        CompletableFuture<Object> mine = new CompletableFuture<>();
        CompletableFuture<Object> running = inFlight.putIfAbsent(key, mine);
        if (running != null) {
            // 已有线程在回源：复用同一结果，不再各打一次库
            try {
                return (T) running.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("缓存装载被中断：" + key, e);
            } catch (java.util.concurrent.ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                if (cause instanceof Error err) {
                    throw err;
                }
                throw new IllegalStateException("缓存装载失败：" + key, cause);
            }
        }

        missCount.incrementAndGet();
        try {
            T value = loader.get();
            if (value != null) {
                store.put(key, new Entry(value, now + effectiveTtl(ttlMillis), seq.incrementAndGet()));
                trim();
            }
            mine.complete(value);
            return value;
        } catch (RuntimeException | Error e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            inFlight.remove(key, mine);
        }
    }

    /** TTL 抖动：仅对 ≥10s 的条目生效，提前 0~10% 过期，打散同一批写入的集中失效 */
    private long effectiveTtl(long ttlMillis) {
        long base = Math.max(ttlMillis, 1);
        if (ttlMillis < 10_000L) {
            return base;
        }
        long jitter = (long) (ttlMillis * 0.1 * ThreadLocalRandom.current().nextDouble());
        return Math.max(1, ttlMillis - jitter);
    }

    /** 容量上限：超限先清过期，再按写入顺序淘汰最旧条目 */
    private void trim() {
        if (store.size() <= max()) {
            return;
        }
        purgeExpired();
        while (store.size() > max()) {
            evictOldest();
        }
    }

    private int max() {
        return Math.max(16, maxEntries);
    }

    private void evictOldest() {
        String oldestKey = null;
        long oldestSeq = Long.MAX_VALUE;
        for (Map.Entry<String, Entry> e : store.entrySet()) {
            if (e.getValue().seq < oldestSeq) {
                oldestSeq = e.getValue().seq;
                oldestKey = e.getKey();
            }
        }
        if (oldestKey != null) {
            store.remove(oldestKey);
        }
    }

    /** 定时清理过期条目（尤其是不再被访问的 key） */
    @Scheduled(fixedDelayString = "${cache.clean-interval-ms:60000}", initialDelayString = "60000")
    public void purgeExpired() {
        long now = System.currentTimeMillis();
        store.entrySet().removeIf(e -> e.getValue().expireAt <= now);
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
