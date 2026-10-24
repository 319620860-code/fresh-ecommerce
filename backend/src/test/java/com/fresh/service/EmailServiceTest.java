package com.fresh.service;

import com.fresh.common.BizException;
import com.fresh.common.MinimalSmtpClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 邮件通道双实现单元测试（纯单元测试，不连接真实 SMTP）。
 *
 * <ul>
 *   <li>{@link MockEmailService}：演示模式语义 + 邮箱脱敏；</li>
 *   <li>{@link SmtpEmailService}：凭证校验、SMTP 失败包装为 BizException、发件人回落。</li>
 * </ul>
 */
class EmailServiceTest {

    // ---------------- Mock 实现 ----------------

    @Test
    @DisplayName("Mock：不真实投递，任意入参均不抛异常")
    void mockNeverThrows() {
        EmailService email = new MockEmailService();
        email.send("buyer@example.com", "【鲜达生鲜】告警", "订单超时");
        email.send(null, null, null);
    }

    @Test
    @DisplayName("Mock：脱敏保留首字符与域名")
    void mockMasksAddress() {
        assertEquals("b***@example.com", MockEmailService.mask("buyer@example.com"));
        assertEquals("***", MockEmailService.mask(null));
        assertEquals("***", MockEmailService.mask("not-an-email"));
    }

    // ---------------- SMTP 实现 ----------------

    /** 记录型客户端替身：捕获发送参数，不触网。 */
    static class RecordingClient extends MinimalSmtpClient {
        String to;
        String subject;
        String content;
        boolean called = false;

        RecordingClient() {
            super("stub", 1, "u", "p", "f");
        }

        @Override
        public void send(String to, String subject, String content) {
            this.to = to;
            this.subject = subject;
            this.content = content;
            this.called = true;
        }
    }

    /** 抛错型客户端替身：模拟 SMTP 网络/协议失败。 */
    static class FailingClient extends MinimalSmtpClient {
        FailingClient() {
            super("stub", 1, "u", "p", "f");
        }

        @Override
        public void send(String to, String subject, String content) throws IOException {
            throw new IOException("535 5.7.8 Authentication failed");
        }
    }

    static class TestableSmtpEmailService extends SmtpEmailService {
        final MinimalSmtpClient client;

        TestableSmtpEmailService(String host, String from, MinimalSmtpClient client) {
            super(host, 465, "sender@qq.com", "auth-code", from);
            this.client = client;
        }

        @Override
        MinimalSmtpClient createClient(String sender) {
            return client;
        }
    }

    @Test
    @DisplayName("SMTP：凭证齐全时透传发送参数（收件/主题/正文）")
    void smtpDelegatesToClient() {
        RecordingClient client = new RecordingClient();
        EmailService email = new TestableSmtpEmailService("smtp.qq.com", "", client);

        email.send("buyer@example.com", "【鲜达生鲜】订单履约超时提醒", "订单 F1 已超时");

        assertTrue(client.called, "应调用 SMTP 客户端");
        assertEquals("buyer@example.com", client.to);
        assertEquals("【鲜达生鲜】订单履约超时提醒", client.subject);
        assertEquals("订单 F1 已超时", client.content);
    }

    @Test
    @DisplayName("SMTP：发送失败包装为 BizException（供派发器记流水，不裸抛 IOException）")
    void smtpFailureWrapped() {
        EmailService email = new TestableSmtpEmailService("smtp.qq.com", "", new FailingClient());

        BizException e = assertThrows(BizException.class,
                () -> email.send("buyer@example.com", "s", "c"));
        assertTrue(e.getMessage().contains("邮件发送失败"));
        assertTrue(e.getMessage().contains("535"), "应保留服务端原因");
    }

    @Test
    @DisplayName("SMTP：host 缺失时明确拒绝，不静默失败")
    void smtpRequiresHost() {
        EmailService email = new TestableSmtpEmailService("", "", new RecordingClient());
        BizException e = assertThrows(BizException.class,
                () -> email.send("buyer@example.com", "s", "c"));
        assertTrue(e.getMessage().contains("email.smtp.host"));
    }

    @Test
    @DisplayName("SMTP：缺少收件地址时明确拒绝")
    void smtpRequiresRecipient() {
        EmailService email = new TestableSmtpEmailService("smtp.qq.com", "", new RecordingClient());
        assertThrows(BizException.class, () -> email.send("  ", "s", "c"));
    }

    @Test
    @DisplayName("SMTP：from 缺省时回落为登录账号")
    void smtpFromFallback() {
        // from 显式为空 → 使用 username（sender@qq.com）；这里仅验证不抛异常且链路可用
        RecordingClient client = new RecordingClient();
        EmailService email = new TestableSmtpEmailService("smtp.qq.com", "", client);
        email.send("buyer@example.com", "s", "c");
        assertTrue(client.called);
    }
}
