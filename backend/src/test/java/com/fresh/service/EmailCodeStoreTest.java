package com.fresh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmailCodeStoreTest {

    @Test
    @DisplayName("验证码只能消费一次，邮箱大小写/场景大小写归一")
    void consumesOnceAndNormalizes() {
        EmailCodeStore store = new EmailCodeStore();
        String code = store.newCode("User@Example.COM", "login");
        assertTrue(store.check("user@example.com", "LOGIN", code));
        assertTrue(store.consume("user@example.com", "LOGIN", code));
        assertFalse(store.check("user@example.com", "LOGIN", code));
    }

    @Test
    @DisplayName("连续错误 5 次后验证码作废")
    void invalidatesAfterFiveWrongAttempts() {
        EmailCodeStore store = new EmailCodeStore();
        String code = store.newCode("user@example.com", "LOGIN");
        for (int i = 0; i < 5; i++) {
            assertFalse(store.check("user@example.com", "LOGIN", "000000"));
        }
        assertFalse(store.check("user@example.com", "LOGIN", code));
    }

    @Test
    @DisplayName("不同场景的验证码互不影响")
    void scenesAreIsolated() {
        EmailCodeStore store = new EmailCodeStore();
        String loginCode = store.newCode("user@example.com", "LOGIN");
        String bindCode = store.newCode("user@example.com", "BIND");
        assertFalse(store.check("user@example.com", "LOGIN", bindCode));
        assertTrue(store.check("user@example.com", "LOGIN", loginCode));
        assertTrue(store.check("user@example.com", "BIND", bindCode));
    }
}
