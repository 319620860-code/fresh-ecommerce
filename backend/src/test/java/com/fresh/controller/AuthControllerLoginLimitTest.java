package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.LoginAttemptGuard;
import com.fresh.common.Result;
import com.fresh.common.SmsRateLimiter;
import com.fresh.common.TokenBlacklist;
import com.fresh.entity.User;
import com.fresh.service.CaptchaService;
import com.fresh.service.CouponService;
import com.fresh.service.EmailCodeService;
import com.fresh.service.InviteService;
import com.fresh.service.SmsService;
import com.fresh.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * H4：登录失败限流与短信通道解耦。
 *
 * <p>关键回归点：默认 {@code sms.provider=mock} 时旧实现整段跳过计数，
 * 现在必须在 mock 下仍然「连续失败到阈值即拒绝」；mock 只影响是否强制图形码。</p>
 */
class AuthControllerLoginLimitTest {

    private UserService userService;
    private CaptchaService captchaService;
    private HttpServletRequest request;
    private LoginAttemptGuard guard;
    private AuthController controller;

    @BeforeEach
    void setUp() {
        userService = mock(UserService.class);
        captchaService = mock(CaptchaService.class);
        request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("203.0.113.7");

        // 阈值调小便于用例覆盖：3 次要求图形码、3 次锁定、锁定 15 分钟
        guard = new LoginAttemptGuard(3, 3, 15, 30, 1000);

        controller = new AuthController();
        ReflectionTestUtils.setField(controller, "userService", userService);
        ReflectionTestUtils.setField(controller, "captchaService", captchaService);
        ReflectionTestUtils.setField(controller, "loginAttemptGuard", guard);
        ReflectionTestUtils.setField(controller, "smsProvider", "mock");
        ReflectionTestUtils.setField(controller, "inviteService", mock(InviteService.class));
        ReflectionTestUtils.setField(controller, "smsService", mock(SmsService.class));
        ReflectionTestUtils.setField(controller, "emailCodeService", mock(EmailCodeService.class));
        ReflectionTestUtils.setField(controller, "tokenBlacklist", mock(TokenBlacklist.class));
        ReflectionTestUtils.setField(controller, "smsRateLimiter", mock(SmsRateLimiter.class));
        ReflectionTestUtils.setField(controller, "couponService", mock(CouponService.class));

        when(userService.login(anyString(), anyString()))
                .thenThrow(new BizException("用户名或密码错误"));
    }

    private AuthController.LoginForm form(String username, String password) {
        AuthController.LoginForm f = new AuthController.LoginForm();
        f.setUsername(username);
        f.setPassword(password);
        return f;
    }

    @Test
    void mockChannelStillLocksAfterThreshold() {
        for (int i = 0; i < 3; i++) {
            assertThrows(BizException.class,
                    () -> controller.login(form("admin", "wrong"), request));
        }
        // 第 4 次：即使密码正确也必须被拒（锁定生效），且不再打到 userService
        BizException e = assertThrows(BizException.class,
                () -> controller.login(form("admin", "correct"), request));
        assertTrue(e.getMessage().contains("登录失败次数过多"), "应提示锁定，实际：" + e.getMessage());
        verify(userService, times(3)).login(anyString(), anyString());
    }

    @Test
    void mockChannelNeverDemandsCaptcha() {
        // mock 下前端没有图形码输入框，达到阈值也不能要求图形码，否则演示登录被锁死
        for (int i = 0; i < 2; i++) {
            assertThrows(BizException.class, () -> controller.login(form("alice", "wrong"), request));
        }
        // 必须用 doReturn：默认 stub 已是 thenThrow，when(mock.login(...)) 会先触发异常
        doReturn("token-abc").when(userService).login("alice", "right");
        User user = new User();
        user.setId(1L);
        user.setUsername("alice");
        user.setRole("USER");
        when(userService.getByUsernameOrPhone("alice")).thenReturn(user);

        Result<Map<String, Object>> ok = controller.login(form("alice", "right"), request);

        assertEquals(200, ok.getCode());
        assertNotNull(ok.getData().get("token"));
        verify(captchaService, never()).verify(any(), any());
    }

    @Test
    void successClearsFailureCount() {
        // 该用例只看「成功后清零」，锁定阈值调高避免第 3 次失败直接锁定
        LoginAttemptGuard g = new LoginAttemptGuard(3, 10, 15, 30, 1000);
        ReflectionTestUtils.setField(controller, "loginAttemptGuard", g);
        for (int i = 0; i < 3; i++) {
            assertThrows(BizException.class, () -> controller.login(form("bob", "wrong"), request));
        }
        assertTrue(g.captchaRequired("bob", "203.0.113.7"));

        doReturn("token-bob").when(userService).login("bob", "right");
        User user = new User();
        user.setId(2L);
        user.setUsername("bob");
        user.setRole("USER");
        when(userService.getByUsernameOrPhone("bob")).thenReturn(user);
        controller.login(form("bob", "right"), request);

        // 成功后两个维度都清零：一次新的失败不足以再次触发图形码
        assertTrue(!g.captchaRequired("bob", "203.0.113.7"));
        assertEquals(0, g.lockedSeconds("bob", "203.0.113.7"));
    }

    @Test
    void realSmsChannelRequiresCaptchaAfterThreshold() {
        ReflectionTestUtils.setField(controller, "smsProvider", "tencent");
        // 该用例只验证图形码门槛，锁定阈值调高，避免第 4 次直接命中锁定分支
        ReflectionTestUtils.setField(controller, "loginAttemptGuard",
                new LoginAttemptGuard(3, 10, 15, 30, 1000));
        when(captchaService.verify(any(), any())).thenReturn(false);
        for (int i = 0; i < 3; i++) {
            assertThrows(BizException.class, () -> controller.login(form("carol", "wrong"), request));
        }
        BizException e = assertThrows(BizException.class,
                () -> controller.login(form("carol", "wrong"), request));
        assertTrue(e.getMessage().contains("图形验证码"), "达阈值后必须先过图形码，实际：" + e.getMessage());
    }
}
