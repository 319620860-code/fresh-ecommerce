package com.fresh.common;

/**
 * 吊销状态存储抽象：屏蔽 Redis 等外部存储细节，便于替换为共享存储并方便单元测试。
 *
 * <p>key 由实现自行定义（如 Redis 实现用 {@code token:blacklist:{userId}}）。</p>
 */
public interface RevocationStore {

    /** 记录某用户的吊销时刻（epoch 毫秒，与 JWT iatMs 同精度，见 BUG-21） */
    void putRevoke(Long userId, long epochMs);

    /** 读取吊销时刻；未记录返回 {@code null} */
    Long getRevoke(Long userId);

    /** 移除某用户的吊销记录 */
    void removeRevoke(Long userId);
}
