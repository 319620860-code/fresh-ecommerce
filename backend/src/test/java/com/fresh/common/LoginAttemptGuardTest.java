package com.fresh.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * H4：密码登录失败计数/锁定与短信通道解耦后的计数语义。
 */
class LoginAttemptGuardTest {

    /** 阈值：3 次要图形码、4 次锁定，便于用例控制 */
    private static LoginAttemptGuard guard() {
        return new LoginAttemptGuard(3, 4, 15, 30, 100);
    }

    @Test
    void locksAfterThresholdAndRejectsWithRemainingSeconds() {
        LoginAttemptGuard g = guard();
        for (int i = 0; i < 4; i++) {
            g.recordFailure("admin", "10.0.0.1");
        }
        long left = g.lockedSeconds("admin", "10.0.0.1");
        assertTrue(left > 0, "达到锁定阈值后应处于锁定期");
        assertTrue(left <= 15 * 60, "锁定剩余时间不超过配置的 15 分钟");
    }

    @Test
    void clearOnSuccessResetsBothDimensions() {
        LoginAttemptGuard g = guard();
        g.recordFailure("bob", "10.0.0.2");
        g.recordFailure("bob", "10.0.0.2");
        g.recordFailure("bob", "10.0.0.2");
        assertTrue(g.captchaRequired("bob", "10.0.0.2"), "3 次失败后应要求图形码");

        g.clear("bob", "10.0.0.2");

        assertFalse(g.captchaRequired("bob", "10.0.0.2"));
        assertEquals(0, g.lockedSeconds("bob", "10.0.0.2"));
    }

    @Test
    void failuresDoNotLeakAcrossAccountsOrIps() {
        LoginAttemptGuard g = guard();
        for (int i = 0; i < 4; i++) {
            g.recordFailure("victim", "10.0.0.3");
        }
        // 另一个账号：不受 victim 的失败次数影响
        assertEquals(0, g.lockedSeconds("other", "10.0.0.9"));
        assertFalse(g.captchaRequired("other", "10.0.0.9"));
        // 同一账号换 IP：账号维度已锁定，仍应被拒（防换 IP 绕过）
        assertTrue(g.lockedSeconds("victim", "10.0.0.99") > 0);
        // 同一 IP 换账号：IP 维度已锁定，仍应被拒（防换号刷）
        assertTrue(g.lockedSeconds("another", "10.0.0.3") > 0);
    }

    @Test
    void captchaThresholdIsLowerThanLockThreshold() {
        LoginAttemptGuard g = guard();
        g.recordFailure("carol", "10.0.0.4");
        g.recordFailure("carol", "10.0.0.4");
        g.recordFailure("carol", "10.0.0.4");
        assertTrue(g.captchaRequired("carol", "10.0.0.4"));
        assertEquals(0, g.lockedSeconds("carol", "10.0.0.4"), "仅达到图形码阈值，不应直接锁定");
    }

    @Test
    void blankAccountDoesNotBreakIpCounting() {
        LoginAttemptGuard g = guard();
        for (int i = 0; i < 4; i++) {
            g.recordFailure("", "10.0.0.5");
        }
        assertTrue(g.lockedSeconds("", "10.0.0.5") > 0, "空账号仍按 IP 维度限流");
    }
}
