package com.fresh.common;

import com.fresh.entity.User;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会员生效等级判据：卡密付费等级在有效期内优先，到期自动回落成长值等级。
 */
class MemberLevelRuleTest {

    private User user(Long growthLevel, Long paidLevel, LocalDateTime expireAt) {
        User u = new User();
        u.setMemberLevelId(growthLevel);
        u.setPaidLevelId(paidLevel);
        u.setMemberExpireAt(expireAt);
        return u;
    }

    @Test
    void paidLevelWinsWhileActive() {
        User u = user(2L, 3L, LocalDateTime.now().plusDays(30));
        assertTrue(MemberLevelRule.paidActive(u));
        assertEquals(3L, MemberLevelRule.effectiveLevelId(u));
    }

    @Test
    void expiredPaidFallsBackToGrowthLevel() {
        User u = user(2L, 3L, LocalDateTime.now().minusDays(1));
        assertFalse(MemberLevelRule.paidActive(u));
        assertEquals(2L, MemberLevelRule.effectiveLevelId(u));
    }

    @Test
    void paidNeedsBothLevelAndExpiry() {
        assertEquals(2L, MemberLevelRule.effectiveLevelId(user(2L, 3L, null)));
        assertEquals(2L, MemberLevelRule.effectiveLevelId(user(2L, null, LocalDateTime.now().plusDays(1))));
    }

    @Test
    void nullSafeDefaults() {
        assertFalse(MemberLevelRule.paidActive(null));
        assertEquals(MemberLevelRule.DEFAULT_LEVEL_ID, MemberLevelRule.effectiveLevelId(null));
        User onlyGrowthNull = new User();
        assertEquals(MemberLevelRule.DEFAULT_LEVEL_ID, MemberLevelRule.effectiveLevelId(onlyGrowthNull));
    }

    @Test
    void displayExpireUsesPaidTimeWhenActive() {
        LocalDateTime fallback = LocalDateTime.of(2027, 1, 1, 0, 0);
        User paid = user(2L, 3L, LocalDateTime.of(2030, 5, 5, 12, 0));
        assertEquals(paid.getMemberExpireAt(), MemberLevelRule.displayExpireAt(paid, fallback));
        User expired = user(2L, 3L, LocalDateTime.now().minusDays(1));
        assertEquals(fallback, MemberLevelRule.displayExpireAt(expired, fallback));
    }
}
