package com.fresh.alert;

import com.fresh.service.EmailService;
import com.fresh.service.SmsService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 告警通道单元测试：短信 / 邮件两个外部通道的入参组装与缺联系方式的拒绝语义。
 * 站内信通道（InboxAlertChannel）只做 DB 写入，由派发器测试覆盖路由。
 */
@ExtendWith(MockitoExtension.class)
class AlertChannelTest {

    @Mock
    private SmsService smsService;
    @Mock
    private EmailService emailService;

    // ---------------- 短信通道 ----------------

    private SmsAlertChannel smsChannel() {
        SmsAlertChannel channel = new SmsAlertChannel();
        ReflectionTestUtils.setField(channel, "smsService", smsService);
        return channel;
    }

    private EmailAlertChannel emailChannel() {
        EmailAlertChannel channel = new EmailAlertChannel();
        ReflectionTestUtils.setField(channel, "emailService", emailService);
        return channel;
    }

    @Test
    @DisplayName("短信通道：按【鲜达生鲜】标题：正文（路由）组装文本并经 SmsService.notify 发出")
    void smsChannelComposesAndDelegates() throws Exception {
        SmsAlertChannel channel = smsChannel();
        AlertMessage msg = AlertMessage.builder()
                .eventKey("SLA_ALERT:1")
                .eventType("SLA_ALERT")
                .phone("13800138000")
                .title("订单履约超时提醒")
                .content("订单 F1 已超预计送达 30 分钟，请及时跟进配送")
                .link("/merchant/orders")
                .build();

        channel.send(msg);

        ArgumentCaptor<String> phone = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(smsService).notify(phone.capture(), text.capture());
        assertEquals("13800138000", phone.getValue());
        assertEquals("【鲜达生鲜】订单履约超时提醒：订单 F1 已超预计送达 30 分钟，请及时跟进配送（/merchant/orders）",
                text.getValue());
    }

    @Test
    @DisplayName("短信通道：标题/正文缺省时仅保留前缀与路由，不产生空段")
    void smsChannelMinimalText() throws Exception {
        SmsAlertChannel channel = smsChannel();
        channel.send(AlertMessage.builder().eventKey("K:1").phone("13800138000").build());

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(smsService).notify(org.mockito.ArgumentMatchers.anyString(), text.capture());
        assertEquals("【鲜达生鲜】", text.getValue());
    }

    @Test
    @DisplayName("短信通道：超长文本截断至 180 字（模板参数按段计费）")
    void smsChannelTruncates() throws Exception {
        SmsAlertChannel channel = smsChannel();
        AlertMessage msg = AlertMessage.builder()
                .eventKey("K:2")
                .phone("13800138000")
                .title("标题")
                .content("长".repeat(500))
                .build();

        channel.send(msg);

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(smsService).notify(org.mockito.ArgumentMatchers.anyString(), text.capture());
        assertEquals(180, text.getValue().length());
    }

    @Test
    @DisplayName("短信通道：缺少手机号时拒绝发送（由派发器记 FAILED 流水）")
    void smsChannelRequiresPhone() {
        SmsAlertChannel channel = smsChannel();
        assertThrows(IllegalStateException.class,
                () -> channel.send(AlertMessage.builder().eventKey("K:3").build()));
        verifyNoInteractions(smsService);
    }

    // ---------------- 邮件通道 ----------------

    @Test
    @DisplayName("邮件通道：主题带【鲜达生鲜】前缀，正文含标题/内容/路由与勿回复提示")
    void emailChannelComposesAndDelegates() throws Exception {
        EmailAlertChannel channel = emailChannel();
        AlertMessage msg = AlertMessage.builder()
                .eventKey("SLA_ALERT:1")
                .email("boss@example.com")
                .title("订单履约超时提醒")
                .content("订单 F1 已超预计送达 30 分钟")
                .link("/merchant/orders")
                .build();

        channel.send(msg);

        ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(emailService).send(to.capture(), subject.capture(), body.capture());
        assertEquals("boss@example.com", to.getValue());
        assertEquals("【鲜达生鲜】订单履约超时提醒", subject.getValue());
        assertTrue(body.getValue().contains("订单 F1 已超预计送达 30 分钟"));
        assertTrue(body.getValue().contains("查看详情：/merchant/orders"));
        assertTrue(body.getValue().endsWith("本邮件由鲜达生鲜系统自动发送，请勿直接回复。"));
    }

    @Test
    @DisplayName("邮件通道：标题缺省时主题回落「系统通知」")
    void emailChannelDefaultSubject() throws Exception {
        EmailAlertChannel channel = emailChannel();
        channel.send(AlertMessage.builder().eventKey("K:4").email("boss@example.com").build());

        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        verify(emailService).send(org.mockito.ArgumentMatchers.anyString(), subject.capture(),
                org.mockito.ArgumentMatchers.anyString());
        assertEquals("【鲜达生鲜】系统通知", subject.getValue());
    }

    @Test
    @DisplayName("邮件通道：缺少邮箱时拒绝发送")
    void emailChannelRequiresEmail() {
        EmailAlertChannel channel = emailChannel();
        assertThrows(IllegalStateException.class,
                () -> channel.send(AlertMessage.builder().eventKey("K:5").build()));
        verifyNoInteractions(emailService);
    }
}
