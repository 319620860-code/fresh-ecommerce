package com.fresh.common;

import com.fresh.entity.User;

import java.time.LocalDateTime;

/**
 * 会员生效等级判据（纯函数，便于单测）。
 *
 * <p>系统里有两条会员来源：成长值升级得到的 {@code member_level_id}，
 * 和卡密激活得到的付费会员 {@code paid_level_id} + {@code member_expire_at}。
 * 付费会员在有效期内优先，到期后自动回落成长值等级——到期判断只看时间，
 * 不写库、不依赖定时任务降级，因此与按成长值重算等级的
 * {@code MemberLevelReviewTask} 互不干扰。</p>
 */
public final class MemberLevelRule {

    /** 兜底等级 id（member_level 中 level=1 普通会员） */
    public static final long DEFAULT_LEVEL_ID = 1L;

    private MemberLevelRule() {
    }

    /** 付费会员是否生效中 */
    public static boolean paidActive(User user) {
        return user != null
                && user.getPaidLevelId() != null
                && user.getMemberExpireAt() != null
                && user.getMemberExpireAt().isAfter(LocalDateTime.now());
    }

    /** 生效等级 id：付费会员优先，其次成长值等级，最后兜底 1 档 */
    public static Long effectiveLevelId(User user) {
        if (user == null) {
            return DEFAULT_LEVEL_ID;
        }
        if (paidActive(user)) {
            return user.getPaidLevelId();
        }
        return user.getMemberLevelId() == null ? DEFAULT_LEVEL_ID : user.getMemberLevelId();
    }

    /** 会员到期展示时间：付费会员取真实到期，否则沿用「注册日起一年」的电子卡口径 */
    public static LocalDateTime displayExpireAt(User user, LocalDateTime fallback) {
        if (paidActive(user)) {
            return user.getMemberExpireAt();
        }
        return fallback;
    }
}
