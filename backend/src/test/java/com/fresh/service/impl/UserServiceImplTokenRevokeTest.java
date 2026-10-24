package com.fresh.service.impl;

import com.fresh.common.TokenBlacklist;
import com.fresh.entity.User;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 改密/找回密码后吊销在飞令牌的回归测试（对应「退出登录/改密不断令牌」缺陷修复）。
 */
@ExtendWith(MockitoExtension.class)
class UserServiceImplTokenRevokeTest {

    @Mock
    private UserMapper userMapper;

    @Mock
    private MerchantMapper merchantMapper;

    @Mock
    private TokenBlacklist tokenBlacklist;

    private UserServiceImpl userService;

    @BeforeEach
    void setUp() {
        userService = new UserServiceImpl();
        // 直接字段注入（@Autowired 字段）
        inject(userService, "userMapper", userMapper);
        inject(userService, "merchantMapper", merchantMapper);
        inject(userService, "tokenBlacklist", tokenBlacklist);
        inject(userService, "passwordEncoder", new BCryptPasswordEncoder());
    }

    private static void inject(Object target, String field, Object value) {
        try {
            java.lang.reflect.Field f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private User existingUser(Long id) {
        User u = new User();
        u.setId(id);
        u.setUsername("user" + id);
        u.setPassword("$2a$10$oldHashPlaceholder");
        return u;
    }

    @Test
    void changePassword_revokesAllTokens() {
        when(userMapper.selectById(3L)).thenReturn(existingUser(3L));

        userService.changePassword(3L, "newPass123");

        // 密码已更新
        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userMapper).updateById(captor.capture());
        assertNotNull(captor.getValue().getPassword());
        assertNotEquals("$2a$10$oldHashPlaceholder", captor.getValue().getPassword());
        // 关键：吊销该用户全部在飞令牌
        verify(tokenBlacklist, times(1)).revokeUser(3L);
        verify(tokenBlacklist, never()).clearUser(any());
    }

    @Test
    void resetPassword_revokesAllTokens() {
        when(userMapper.selectById(5L)).thenReturn(existingUser(5L));

        userService.resetPassword(5L, "resetPass123");

        verify(userMapper).updateById(any(User.class));
        // 找回密码同样必须即时吊销旧令牌（原凭证可能已泄露）
        verify(tokenBlacklist, times(1)).revokeUser(5L);
    }

    @Test
    void changePassword_userNotFound_noRevoke() {
        when(userMapper.selectById(99L)).thenReturn(null);

        assertThrows(com.fresh.common.BizException.class,
                () -> userService.changePassword(99L, "whatever1"));
        verify(tokenBlacklist, never()).revokeUser(any());
        verify(userMapper, never()).updateById(any(User.class));
    }
}
