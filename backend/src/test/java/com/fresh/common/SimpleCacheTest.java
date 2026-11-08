package com.fresh.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M3：进程内缓存的容量上限、过期清理与命中率。
 */
class SimpleCacheTest {

    @Test
    @DisplayName("超过容量上限时淘汰最旧条目，size 不超过上限")
    void maxSizeEvictsOldest() {
        SimpleCache cache = new SimpleCache();
        ReflectionTestUtils.setField(cache, "maxEntries", 16);

        for (int i = 0; i < 20; i++) {
            int idx = i;
            cache.get("k" + idx, 60_000L, () -> "v" + idx);
        }

        assertTrue(cache.size() <= 16, "size=" + cache.size());
        // 最旧 key 已被淘汰，再次读取会重新装载
        boolean[] reloaded = {false};
        cache.get("k0", 60_000L, () -> {
            reloaded[0] = true;
            return "v0";
        });
        assertTrue(reloaded[0], "最旧 key 应被淘汰");
    }

    @Test
    @DisplayName("定时清理会移除过期条目（即使不再被访问）")
    void purgeExpiredRemovesStaleEntries() throws InterruptedException {
        SimpleCache cache = new SimpleCache();
        cache.get("short", 10L, () -> "v");
        cache.get("long", 60_000L, () -> "v");

        Thread.sleep(30L);
        cache.purgeExpired();

        assertEquals(1, cache.size(), "过期条目应被清理，长 TTL 条目保留");
        assertEquals("v", cache.get("long", 60_000L, () -> "loaded"));
    }

    @Test
    @DisplayName("TTL 内命中、过期后重新装载，命中/未命中计数正确")
    void hitMissAndTtl() throws InterruptedException {
        SimpleCache cache = new SimpleCache();

        assertEquals("v", cache.get("k", 100L, () -> "v"));
        assertEquals("v", cache.get("k", 100L, () -> "v"));
        assertEquals(1, cache.getHitCount());
        assertEquals(1, cache.getMissCount());

        Thread.sleep(150L);
        assertEquals("new", cache.get("k", 100L, () -> "new"));
        assertEquals(2, cache.getMissCount());
    }

    @Test
    @DisplayName("热点 key 过期瞬间并发未命中只回源一次（防击穿）")
    void concurrentMissLoadsOnce() throws Exception {
        SimpleCache cache = new SimpleCache();
        AtomicInteger loads = new AtomicInteger();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return cache.get("hot", 60_000L, () -> {
                    loads.incrementAndGet();
                    try {
                        Thread.sleep(60L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return "v";
                });
            }));
        }
        start.countDown();
        for (Future<String> f : futures) {
            assertEquals("v", f.get());
        }
        pool.shutdownNow();
        assertEquals(1, loads.get(), "同一 key 的并发未命中应合并为一次回源");
    }
}
