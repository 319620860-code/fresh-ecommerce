package com.fresh.common;

/**
 * 服务端令牌吊销表（轻量级黑名单）契约。
 *
 * <p>JWT 本身无状态、无法主动失效。本组件以「用户级吊销时间戳」实现登出 / 强制下线能力——
 * 记录每个被吊销用户的最新吊销时刻，拦截器据此拒绝所有签发时刻早于该时刻的令牌。
 * 新签发的令牌（iat 晚于吊销时刻）不受影响，因此「登出后重新登录」可正常生效。</p>
 *
 * <p>适用场景：用户主动登出、管理员禁用/启用的账号。应对「盗号场景下让已泄露令牌即时失效」。</p>
 *
 * <p><b>多实例部署：</b>本接口有两个实现，由配置 {@code token.blacklist.store} 选择——
 * <ul>
 *   <li>{@code memory}（默认）：进程内 {@code ConcurrentHashMap}，零依赖，单实例/中小并发足够；
 *       但多实例下各实例吊销状态不共享。</li>
 *   <li>{@code redis}：基于 {@code StringRedisTemplate} 的共享存储，多实例部署时吊销即时全局生效。</li>
 * </ul>
 * Redis 实现在 Redis 不可用时自动降级为进程内 {@code ConcurrentHashMap}，不中断登出 / 禁用链路。</p>
 */
public interface TokenBlacklist {

    /** 吊销某用户全部在飞令牌（登出 / 被禁用时调用） */
    void revokeUser(Long userId);

    /** 清除某用户的吊销标记（账号重新启用时调用） */
    void clearUser(Long userId);

    /**
     * 判断令牌是否已被吊销。
     *
     * <p>判定规则为 {@code issuedAtMs < 吊销时刻}（均为毫秒精度）——JWT 携带毫秒级
     * {@code iatMs} claim，吊销时刻也取毫秒，故「登出前签发」与「登出后签发」严格可区分，
     * 既不放过旧令牌（秒级漏判的 BUG-21），也不误伤同秒重新登录的新令牌。
     * 无 {@code iatMs} 的旧 token 由拦截器回退为秒级 iat（毫秒值），比较仍成立。</p>
     *
     * @param userId        令牌中的用户 ID
     * @param issuedAtMs    令牌签发时刻（epoch 毫秒，取自 JWT iatMs claim；旧 token 为 iat*1000）
     * @return true 表示该令牌在吊销时刻之前签发，应视为失效
     */
    boolean isRevoked(Long userId, long issuedAtMs);
}
