package com.fresh.alert;

import com.fresh.common.Result;
import com.fresh.entity.User;
import com.fresh.mapper.AlertDispatchLogMapper;
import com.fresh.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 内部告警入口单元测试：共享密钥鉴权、参数校验、联系方式补全、派发透传。
 *
 * <p>安全面是本类的重点：入口不依赖登录态，令牌就是唯一门禁，
 * 因此「未配置 / 缺失 / 不匹配」三条拒绝路径与「配置后正常放行」必须同时有覆盖。</p>
 */
@ExtendWith(MockitoExtension.class)
class InternalAlertControllerTest {

    @Mock
    private UserMapper userMapper;

    @Mock
    private AlertDispatchLogMapper dispatchLogMapper;

    private AlertProperties properties;
    private AlertDispatcher dispatcher;
    private InternalAlertController controller;
    private RecordingChannel channel;

    /** 记录收到的告警消息，供断言透传字段。 */
    static class RecordingChannel implements AlertChannel {
        final String name;
        AlertMessage last;

        RecordingChannel(String name) {
            this.name = name;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public void send(AlertMessage msg) {
            this.last = msg;
        }
    }

    @BeforeEach
    void setUp() {
        properties = new AlertProperties();
        dispatcher = new AlertDispatcher();
        ReflectionTestUtils.setField(dispatcher, "dispatchLogMapper", dispatchLogMapper);
        ReflectionTestUtils.setField(dispatcher, "properties", properties);
        channel = new RecordingChannel("inbox");
        ReflectionTestUtils.setField(dispatcher, "channels", List.of(channel));

        controller = new InternalAlertController();
        ReflectionTestUtils.setField(controller, "alertDispatcher", dispatcher);
        ReflectionTestUtils.setField(controller, "properties", properties);
        ReflectionTestUtils.setField(controller, "userMapper", userMapper);
    }

    private InternalAlertController.AlertEventRequest req() {
        InternalAlertController.AlertEventRequest r = new InternalAlertController.AlertEventRequest();
        r.eventKey = "REGRESSION_FAIL:L1:20261022163500";
        r.eventType = "REGRESSION_FAIL";
        r.targetUserId = 7L;
        r.title = "【回归失败】L1 1 个套件未通过";
        r.content = "api_e2e：PASS=44 FAIL=2";
        r.link = null;
        return r;
    }

    @Test
    @DisplayName("鉴权：令牌缺失 → 403 且不派发")
    void missingTokenRejected() {
        Result<Map<String, Object>> result = controller.dispatch(null, req());

        assertEquals(403, result.getCode());
        assertNull(channel.last, "鉴权失败不应触发派发");
    }

    @Test
    @DisplayName("鉴权：令牌不匹配 → 403 且不派发")
    void wrongTokenRejected() {
        properties.setInternalToken("right-token");

        Result<Map<String, Object>> result = controller.dispatch("wrong-token", req());

        assertEquals(403, result.getCode());
        assertNull(channel.last);
    }

    @Test
    @DisplayName("鉴权：后端未配置 internal-token → 一律 403（入口默认关闭）")
    void unconfiguredTokenAlwaysRejected() {
        // properties.internalToken 默认空
        Result<Map<String, Object>> result = controller.dispatch("anything", req());

        assertEquals(403, result.getCode());
        assertNull(channel.last);
    }

    @Test
    @DisplayName("校验：缺 eventKey → 400")
    void missingEventKeyRejected() {
        properties.setInternalToken("t");
        InternalAlertController.AlertEventRequest r = req();
        r.eventKey = "  ";

        Result<Map<String, Object>> result = controller.dispatch("t", r);

        assertEquals(400, result.getCode());
        assertNull(channel.last);
    }

    @Test
    @DisplayName("校验：缺 targetUserId → 400")
    void missingTargetUserRejected() {
        properties.setInternalToken("t");
        InternalAlertController.AlertEventRequest r = req();
        r.targetUserId = null;

        Result<Map<String, Object>> result = controller.dispatch("t", r);

        assertEquals(400, result.getCode());
        assertNull(channel.last);
    }

    @Test
    @DisplayName("正常投递：200、事件透传到通道、联系方式脱敏回显")
    void happyPathDispatches() {
        properties.setInternalToken("t");
        when(userMapper.selectById(7L)).thenReturn(userWith("13800138000", "boss@example.com"));

        Result<Map<String, Object>> result = controller.dispatch("t", req());

        assertEquals(200, result.getCode());
        assertNotNull(channel.last, "应透传到派发器");
        assertEquals("REGRESSION_FAIL:L1:20261022163500", channel.last.getEventKey());
        assertEquals("REGRESSION_FAIL", channel.last.getEventType());
        assertEquals(7L, channel.last.getTargetUserId());
        assertEquals("13800138000", channel.last.getPhone());
        assertEquals("boss@example.com", channel.last.getEmail());
        assertEquals("138****", result.getData().get("phoneMasked"));
        assertEquals("b***@example.com", result.getData().get("emailMasked"));
    }

    @Test
    @DisplayName("联系方式：请求未带 phone/email 时按 targetUserId 补全")
    void contactFilledFromUser() {
        properties.setInternalToken("t");
        InternalAlertController.AlertEventRequest r = req();
        r.phone = null;
        r.email = null;
        when(userMapper.selectById(7L)).thenReturn(userWith("13900139000", "ops@example.com"));

        controller.dispatch("t", r);

        assertEquals("13900139000", channel.last.getPhone());
        assertEquals("ops@example.com", channel.last.getEmail());
    }

    @Test
    @DisplayName("联系方式：用户不存在时不阻断派发（手机/邮箱留空，站内信仍可达）")
    void unknownUserStillDispatches() {
        properties.setInternalToken("t");
        when(userMapper.selectById(7L)).thenReturn(null);

        Result<Map<String, Object>> result = controller.dispatch("t", req());

        assertEquals(200, result.getCode());
        assertNotNull(channel.last);
        assertNull(channel.last.getPhone());
    }

    @Test
    @DisplayName("幂等键：派发流水按 event_key+channel 去重由派发器负责，入口只透传")
    void eventKeyPassedThrough() {
        properties.setInternalToken("t");
        when(userMapper.selectById(7L)).thenReturn(userWith("13800138000", "boss@example.com"));

        controller.dispatch("t", req());

        ArgumentCaptor<com.fresh.entity.AlertDispatchLog> captor =
                ArgumentCaptor.forClass(com.fresh.entity.AlertDispatchLog.class);
        verify(dispatchLogMapper).insert((com.fresh.entity.AlertDispatchLog) captor.capture());
        assertEquals("REGRESSION_FAIL:L1:20261022163500", captor.getValue().getEventKey());
        assertEquals("SUCCESS", captor.getValue().getStatus());
    }

    @Test
    @DisplayName("白名单：alert.channels 不含 inbox 时入口仍返回 200（派发器内部跳过）")
    void channelWhitelistStillGates() {
        properties.setInternalToken("t");
        properties.setChannels(List.of("email"));
        when(userMapper.selectById(7L)).thenReturn(userWith("13800138000", "boss@example.com"));

        Result<Map<String, Object>> result = controller.dispatch("t", req());

        assertEquals(200, result.getCode());
        assertNull(channel.last, "白名单外通道不发送");
        verify(dispatchLogMapper, never()).insert((com.fresh.entity.AlertDispatchLog) any());
    }

    private static User userWith(String phone, String email) {
        User u = new User();
        u.setId(7L);
        u.setPhone(phone);
        u.setEmail(email);
        return u;
    }
}
