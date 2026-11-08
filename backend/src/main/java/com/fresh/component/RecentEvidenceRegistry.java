package com.fresh.component;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 近期上传凭证登记：售后凭证刚上传、工单尚未提交时，前端需要立即预览图片。
 * 此刻数据库里还没有工单引用该文件，因此按「最近上传人」临时放行，过期后仅工单归属可用。
 */
@Component
public class RecentEvidenceRegistry {

    /** 上传后 24 小时内本人可预览 */
    private static final long PREVIEW_TTL_MS = 24L * 60 * 60 * 1000;

    private final ConcurrentMap<String, Entry> entries = new ConcurrentHashMap<>();

    public void mark(String filename, Long userId) {
        if (filename == null || userId == null) {
            return;
        }
        Entry entry = entries.computeIfAbsent(filename, key -> new Entry());
        synchronized (entry) {
            entry.uploadedAt = System.currentTimeMillis();
            entry.userIds.add(userId);
        }
    }

    public boolean canPreview(String filename, Long userId) {
        if (filename == null || userId == null) {
            return false;
        }
        Entry entry = entries.get(filename);
        if (entry == null) {
            return false;
        }
        synchronized (entry) {
            if (System.currentTimeMillis() - entry.uploadedAt > PREVIEW_TTL_MS) {
                entries.remove(filename, entry);
                return false;
            }
            return entry.userIds.contains(userId);
        }
    }

    private static final class Entry {
        private final Set<Long> userIds = ConcurrentHashMap.newKeySet();
        private volatile long uploadedAt = System.currentTimeMillis();
    }
}
