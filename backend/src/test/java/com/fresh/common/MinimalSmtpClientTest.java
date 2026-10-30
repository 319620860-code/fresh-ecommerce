package com.fresh.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MinimalSmtpClient 单元测试：以脚本化 {@link MinimalSmtpClient.Transport} 替身驱动完整
 * 命令序列，无需真实网络；响应解析（多行续读）用 StringReader 直接验证。
 */
class MinimalSmtpClientTest {

    /** 脚本化传输替身：按队列依次返回响应，并记录已发送的命令。 */
    static class FakeTransport implements MinimalSmtpClient.Transport {
        final Deque<String> responses = new ArrayDeque<>();
        final List<String> commands = new ArrayList<>();
        boolean closed = false;

        FakeTransport script(String... lines) {
            for (String l : lines) {
                responses.add(l);
            }
            return this;
        }

        @Override
        public void send(String line) {
            commands.add(line);
        }

        @Override
        public String readResponse() {
            return responses.isEmpty() ? null : responses.poll();
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    static class FakeFactory implements MinimalSmtpClient.TransportFactory {
        final FakeTransport transport;
        boolean opened = false;

        FakeFactory(FakeTransport transport) {
            this.transport = transport;
        }

        @Override
        public MinimalSmtpClient.Transport open(String host, int port, int timeoutMs) {
            opened = true;
            return transport;
        }
    }

    private static final String[] HAPPY_PATH = {
            "220 smtp.example.com ESMTP ready",
            "250-smtp.example.com\r\n250-PIPELINING\r\n250 AUTH LOGIN PLAIN",
            "334 VXNlcm5hbWU6",
            "334 UGFzc3dvcmQ6",
            "235 2.7.0 Authentication successful",
            "250 2.1.0 Ok",
            "250 2.1.5 Ok",
            "354 End data with <CR><LF>.<CR><LF>",
            "250 2.0.0 Ok: queued as 12345",
            "221 2.0.0 Bye"
    };

    private FakeTransport transport;
    private MinimalSmtpClient client;

    private void givenHappyPath() {
        transport = new FakeTransport().script(HAPPY_PATH);
        client = new MinimalSmtpClient("smtp.example.com", 465, "sender@qq.com", "auth-code",
                "sender@qq.com", 5000, new FakeFactory(transport));
    }

    @Test
    @DisplayName("完整命令序列：EHLO→AUTH LOGIN( base64 凭证 )→MAIL FROM→RCPT TO→DATA→QUIT")
    void happyPathCommandSequence() throws IOException {
        givenHappyPath();
        client.send("buyer@example.com", "告警通知", "订单已超时");

        List<String> cmds = transport.commands;
        assertEquals("EHLO " + transportHostname(), cmds.get(0));
        assertEquals("AUTH LOGIN", cmds.get(1));
        assertEquals(java.util.Base64.getEncoder().encodeToString("sender@qq.com".getBytes()), cmds.get(2));
        assertEquals(java.util.Base64.getEncoder().encodeToString("auth-code".getBytes()), cmds.get(3));
        assertEquals("MAIL FROM:<sender@qq.com>", cmds.get(4));
        assertEquals("RCPT TO:<buyer@example.com>", cmds.get(5));
        assertEquals("DATA", cmds.get(6));
        String encodedFromName = "=?UTF-8?B?"
                + java.util.Base64.getEncoder().encodeToString("鲜达生鲜".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                + "?=";
        assertTrue(cmds.get(7).startsWith("From: " + encodedFromName + " <sender@qq.com>"),
                "DATA 载荷应含 RFC2047 编码的 From 显示名");
        assertTrue(cmds.get(7).contains("Subject: =?UTF-8?B?"), "Subject 应为 RFC2047 base64");
        assertTrue(cmds.get(7).contains("Content-Transfer-Encoding: base64"), "正文应 base64 编码");
        assertTrue(cmds.get(7).endsWith("\r\n."), "DATA 载荷应以单独一行点号结束");
        assertEquals("QUIT", cmds.get(8));
        assertTrue(transport.closed, "发送完成后应关闭传输层");
    }

    @Test
    @DisplayName("服务端拒绝（如 535 鉴权失败）应抛出 IOException 并带上响应内容")
    void authFailureThrows() {
        transport = new FakeTransport().script(
                "220 ready",
                "250 OK",
                "334 VXNlcm5hbWU6",
                "334 UGFzc3dvcmQ6",
                "535 5.7.8 Authentication failed");
        client = new MinimalSmtpClient("smtp.example.com", 465, "u", "bad", "u@x.com",
                5000, new FakeFactory(transport));

        IOException e = assertThrows(IOException.class,
                () -> client.send("to@example.com", "s", "c"));
        assertTrue(e.getMessage().contains("535"), "错误信息应包含服务端响应");
        assertTrue(e.getMessage().contains("AUTH 密码"), "错误信息应指明失败步骤");
    }

    @Test
    @DisplayName("连接响应非 220 应立即失败（不发任何命令）")
    void badGreetingFailsFast() {
        transport = new FakeTransport().script("554 service unavailable");
        client = new MinimalSmtpClient("smtp.example.com", 465, "u", "p", "u@x.com",
                5000, new FakeFactory(transport));

        assertThrows(IOException.class, () -> client.send("to@example.com", "s", "c"));
        assertTrue(transport.commands.isEmpty(), " greeting 失败时不应继续发送命令");
    }

    @Test
    @DisplayName("多行响应解析：250- 续读至 250 终止行")
    void multilineResponseParsed() throws IOException {
        String text = MinimalSmtpClient.readSmtpResponse(
                new BufferedReader(new StringReader("250-a\r\n250-b\r\n250 final\r\n")));
        assertEquals("250-a\r\n250-b\r\n250 final", text);
    }

    @Test
    @DisplayName("单行响应解析：原样返回")
    void singleLineResponseParsed() throws IOException {
        String text = MinimalSmtpClient.readSmtpResponse(new BufferedReader(new StringReader("354 go ahead\r\n")));
        assertEquals("354 go ahead", text);
    }

    @Test
    @DisplayName("连接被关闭（null 行）应抛出明确异常")
    void closedConnectionThrows() {
        assertThrows(IOException.class, () ->
                MinimalSmtpClient.readSmtpResponse(new BufferedReader(new StringReader(""))));
    }

    private static String transportHostname() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "localhost";
        }
    }
}
