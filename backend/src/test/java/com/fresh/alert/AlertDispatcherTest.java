package com.fresh.alert;

import com.fresh.entity.AlertDispatchLog;
import com.fresh.mapper.AlertDispatchLogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 告警派发器单元测试：白名单门控、supports 路由、幂等去重、单通道隔离、全程不抛异常。
 *
 * <p>这些正是生产上最容易踩坑的四件事：通道误开导致演示环境群发短信、
 * 定时扫描重复骚扰商家、一个通道挂掉拖垮整条派发链、告警异常回滚业务事务。</p>
 */
@ExtendWith(MockitoExtension.class)
class AlertDispatcherTest {

    @Mock
    private AlertDispatchLogMapper dispatchLogMapper;

    private AlertProperties properties;
    private AlertDispatcher dispatcher;

    /** 测试通道：记录发送次数，可按需抛错。 */
    static class RecordingChannel implements AlertChannel {
        final String name;
        final boolean fail;
        int sent = 0;

        RecordingChannel(String name, boolean fail) {
            this.name = name;
            this.fail = fail;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public void send(AlertMessage msg) throws Exception {
            sent++;
            if (fail) {
                throw new RuntimeException("channel boom");
            }
        }
    }

    /** 只支持指定事件类型的通道。 */
    static class TypedChannel extends RecordingChannel {
        private final String eventType;

        TypedChannel(String name, String eventType) {
            super(name, false);
            this.eventType = eventType;
        }

        @Override
        public boolean supports(String eventType) {
            return this.eventType.equals(eventType);
        }
    }

    private AlertMessage msg(String eventKey, String eventType) {
        return AlertMessage.builder()
                .eventKey(eventKey)
                .eventType(eventType)
                .targetUserId(1L)
                .title("t")
                .content("c")
                .build();
    }

    @BeforeEach
    void setUp() {
        properties = new AlertProperties();
        dispatcher = new AlertDispatcher();
        ReflectionTestUtils.setField(dispatcher, "dispatchLogMapper", dispatchLogMapper);
        ReflectionTestUtils.setField(dispatcher, "properties", properties);
    }

    private void givenChannels(AlertChannel... channels) {
        ReflectionTestUtils.setField(dispatcher, "channels", List.of(channels));
    }

    @Test
    @DisplayName("白名单门控：未列入 alert.channels 的通道不发送")
    void channelWhitelistGates() {
        RecordingChannel inbox = new RecordingChannel("inbox", false);
        RecordingChannel sms = new RecordingChannel("sms", false);
        givenChannels(inbox, sms);
        properties.setChannels(List.of("inbox"));

        dispatcher.dispatch(msg("K:1", "SLA_ALERT"));

        assertEquals(1, inbox.sent, "白名单内通道应发送");
        assertEquals(0, sms.sent, "白名单外通道应跳过");
    }

    @Test
    @DisplayName("总开关关闭：不发送、不写流水")
    void disabledSwitchesOff() {
        RecordingChannel inbox = new RecordingChannel("inbox", false);
        givenChannels(inbox);
        properties.setEnabled(false);

        dispatcher.dispatch(msg("K:2", "SLA_ALERT"));

        assertEquals(0, inbox.sent);
        verify(dispatchLogMapper, never()).insert(any(AlertDispatchLog.class));
    }

    @Test
    @DisplayName("eventKey 为空：直接忽略，不触达任何通道")
    void blankEventKeyIgnored() {
        RecordingChannel inbox = new RecordingChannel("inbox", false);
        givenChannels(inbox);

        dispatcher.dispatch(AlertMessage.builder().eventType("SLA_ALERT").targetUserId(1L).build());
        dispatcher.dispatch(AlertMessage.builder().eventKey("  ").eventType("SLA_ALERT").build());

        assertEquals(0, inbox.sent);
    }

    @Test
    @DisplayName("事件类型路由：supports=false 的通道跳过")
    void typedRouting() {
        TypedChannel slaOnly = new TypedChannel("webhook", "SLA_ALERT");
        givenChannels(slaOnly);
        properties.setChannels(List.of("webhook"));

        dispatcher.dispatch(msg("K:3", "SLA_ALERT"));
        assertEquals(1, slaOnly.sent);

        dispatcher.dispatch(msg("K:4", "STOCK_LOW"));
        assertEquals(1, slaOnly.sent, "不支持的事件类型不应重复计数");
    }

    @Test
    @DisplayName("幂等去重：同一 eventKey+channel 已有流水则跳过")
    void idempotentByEventKey() {
        RecordingChannel inbox = new RecordingChannel("inbox", false);
        givenChannels(inbox);
        when(dispatchLogMapper.selectCount(any())).thenReturn(1L);

        dispatcher.dispatch(msg("K:5", "SLA_ALERT"));

        assertEquals(0, inbox.sent, "已派发过的告警不应重复发送");
    }

    @Test
    @DisplayName("单通道隔离：一个通道抛错，其余通道照常发送且不向调用方抛异常")
    void channelFailureIsolated() {
        RecordingChannel bad = new RecordingChannel("sms", true);
        RecordingChannel inbox = new RecordingChannel("inbox", false);
        givenChannels(bad, inbox);
        properties.setChannels(List.of("sms", "inbox"));
        when(dispatchLogMapper.selectCount(any())).thenReturn(0L);

        assertDoesNotThrow(() -> dispatcher.dispatch(msg("K:6", "SLA_ALERT")));

        assertEquals(1, bad.sent);
        assertEquals(1, inbox.sent, "故障通道不得阻断其他通道");
    }

    @Test
    @DisplayName("派发流水：成功记 SUCCESS，失败记 FAILED 且带错误原因")
    void dispatchLogRecordsStatus() {
        RecordingChannel bad = new RecordingChannel("sms", true);
        givenChannels(bad);
        properties.setChannels(List.of("sms"));
        when(dispatchLogMapper.selectCount(any())).thenReturn(0L);

        dispatcher.dispatch(msg("K:7", "SLA_ALERT"));

        ArgumentCaptor<AlertDispatchLog> captor = ArgumentCaptor.forClass(AlertDispatchLog.class);
        verify(dispatchLogMapper, times(1)).insert(captor.capture());
        AlertDispatchLog record = captor.getValue();
        assertEquals("FAILED", record.getStatus());
        assertEquals("sms", record.getChannel());
        assertEquals("K:7", record.getEventKey());
        assertEquals("channel boom", record.getErrorMsg());
    }

    @Test
    @DisplayName("目标地址落流水：sms 通道记手机号、email 通道记邮箱")
    void targetAddrRecorded() {
        RecordingChannel sms = new RecordingChannel("sms", false);
        givenChannels(sms);
        properties.setChannels(List.of("sms"));
        when(dispatchLogMapper.selectCount(any())).thenReturn(0L);

        dispatcher.dispatch(AlertMessage.builder()
                .eventKey("K:8")
                .eventType("SLA_ALERT")
                .targetUserId(1L)
                .phone("13800138000")
                .email("boss@example.com")
                .build());

        ArgumentCaptor<AlertDispatchLog> captor = ArgumentCaptor.forClass(AlertDispatchLog.class);
        verify(dispatchLogMapper).insert(captor.capture());
        assertEquals("13800138000", captor.getValue().getTargetAddr());
    }
}
