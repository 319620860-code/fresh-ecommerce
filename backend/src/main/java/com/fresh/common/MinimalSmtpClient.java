package com.fresh.common;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 最小 SMTP 客户端（零依赖，隐式 SSL / 465）。
 *
 * <p>与项目内其它外部通道保持一致的做法：{@code TencentSmsService} 直连 TC3 签名 HTTP、
 * {@code MinimalMqttClient} 自实现 MQTT 3.1.1——都不引第三方 SDK。本类只需 SMTP 的一个
 * 子集：EHLO → AUTH LOGIN → MAIL FROM → RCPT TO → DATA → QUIT，正文整体 base64 编码，
 * 从而绕开点线填充、8bit 传输与长行折行问题。</p>
 *
 * <p>为什么不用 spring-boot-starter-mail：演示/评审核验机的本地 Maven 仓库不一定有
 * jakarta.mail 制品（历史上 MinimalMqttClient 正是因公网镜像缺 Paho 而自实现），
 * 零依赖可保证任何环境一键构建通过。</p>
 *
 * <p>可测试性：网络层抽象为 {@link Transport}/{@link TransportFactory}，
 * 单元测试用脚本化响应替身驱动完整命令序列，无需真实网络。</p>
 */
public class MinimalSmtpClient {

    /** 传输层抽象（便于测试替身）。 */
    public interface Transport extends AutoCloseable {
        /** 发送一行命令（自动补 CRLF）。 */
        void send(String line) throws IOException;

        /** 读取一条完整 SMTP 响应（多行 "250-..." 会续读到 "250 ..." 为止）。 */
        String readResponse() throws IOException;

        /** 将明文连接升级为 TLS（STARTTLS，587 常用）；默认实现不支持升级。 */
        default Transport startTls(String host) throws IOException {
            throw new IOException("当前传输不支持 STARTTLS");
        }

        @Override
        void close() throws IOException;
    }

    /** 传输层工厂：默认实现走 SSL Socket。 */
    public interface TransportFactory {
        Transport open(String host, int port, int connectTimeoutMs) throws IOException;
    }

    /** 默认 SSL 传输工厂（465 隐式 SSL）。 */
    public static class SslTransportFactory implements TransportFactory {
        @Override
        public Transport open(String host, int port, int connectTimeoutMs) throws IOException {
            SSLSocket socket = (SSLSocket) SSLSocketFactory.getDefault().createSocket();
            socket.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            socket.setSoTimeout(Math.max(connectTimeoutMs, 10_000));
            socket.startHandshake();
            return new SocketTransport(socket);
        }
    }

    /** 明文传输工厂（配合 STARTTLS 使用，端口通常为 587）。 */
    public static class PlainTransportFactory implements TransportFactory {
        @Override
        public Transport open(String host, int port, int connectTimeoutMs) throws IOException {
            Socket socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            socket.setSoTimeout(Math.max(connectTimeoutMs, 10_000));
            return new SocketTransport(socket);
        }
    }

    /** 基于 Socket 的传输实现。 */
    public static class SocketTransport implements Transport {
        private final Socket socket;
        private final BufferedReader reader;
        private final BufferedWriter writer;

        public SocketTransport(Socket socket) throws IOException {
            this.socket = socket;
            this.reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            this.writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        }

        @Override
        public Transport startTls(String host) throws IOException {
            SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(socket, host, socket.getPort(), true);
            ssl.setUseClientMode(true);
            ssl.startHandshake();
            return new SocketTransport(ssl);
        }

        @Override
        public void send(String line) throws IOException {
            writer.write(line);
            writer.write("\r\n");
            writer.flush();
        }

        @Override
        public String readResponse() throws IOException {
            return readSmtpResponse(reader);
        }

        @Override
        public void close() throws IOException {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 关闭失败不影响主流程
            }
        }
    }

    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final String from;
    private final int connectTimeoutMs;
    private final TransportFactory factory;
    private final boolean startTls;

    public MinimalSmtpClient(String host, int port, String username, String password, String from) {
        this(host, port, username, password, from, 10_000, new SslTransportFactory(), false);
    }

    public MinimalSmtpClient(String host, int port, String username, String password, String from,
                             boolean startTls) {
        this(host, port, username, password, from, 10_000,
                startTls ? new PlainTransportFactory() : new SslTransportFactory(), startTls);
    }

    public MinimalSmtpClient(String host, int port, String username, String password, String from,
                             int connectTimeoutMs, TransportFactory factory) {
        this(host, port, username, password, from, connectTimeoutMs, factory, false);
    }

    public MinimalSmtpClient(String host, int port, String username, String password, String from,
                             int connectTimeoutMs, TransportFactory factory, boolean startTls) {
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.from = from;
        this.connectTimeoutMs = connectTimeoutMs;
        this.factory = factory;
        this.startTls = startTls;
    }

    /**
     * 发送一封纯文本邮件（UTF-8，Subject 与正文均 base64 编码）。
     *
     * @throws IOException 网络或 SMTP 协议错误（含服务端拒绝原因）
     */
    public void send(String to, String subject, String content) throws IOException {
        Transport t = factory.open(host, port, connectTimeoutMs);
        try {
            expect(t.readResponse(), 220, "连接");

            t.send("EHLO " + localHostname());
            expect(t.readResponse(), 250, "EHLO");

            if (startTls) {
                t.send("STARTTLS");
                expect(t.readResponse(), 220, "STARTTLS");
                t = t.startTls(host);
                t.send("EHLO " + localHostname());
                expect(t.readResponse(), 250, "EHLO(TLS)");
            }

            t.send("AUTH LOGIN");
            expect(t.readResponse(), 334, "AUTH LOGIN");
            t.send(base64(username));
            expect(t.readResponse(), 334, "AUTH 用户名");
            t.send(base64(password));
            expect(t.readResponse(), 235, "AUTH 密码");

            t.send("MAIL FROM:<" + from + ">");
            expect(t.readResponse(), 250, "MAIL FROM");
            t.send("RCPT TO:<" + to + ">");
            expect(t.readResponse(), 250, "RCPT TO");

            t.send("DATA");
            expect(t.readResponse(), 354, "DATA");
            t.send(buildMessage(from, to, subject, content));
            expect(t.readResponse(), 250, "正文投递");

            t.send("QUIT");
            // QUIT 的 221 响应不强制校验：邮件已入服务端队列
        } finally {
            t.close();
        }
    }

    /** 组装完整报文（头 + 空行 + base64 正文 + 结束点）。 */
    static String buildMessage(String from, String to, String subject, String content) {
        String encodedSubject = "=?UTF-8?B?" + base64(subject) + "?=";
        String encodedFromName = "=?UTF-8?B?" + base64("鲜达生鲜") + "?=";
        String encodedBody = Base64.getMimeEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8));
        return "From: " + encodedFromName + " <" + from + ">\r\n"
                + "To: <" + to + ">\r\n"
                + "Subject: " + encodedSubject + "\r\n"
                + "Date: " + new java.util.Date().toInstant().toString() + "\r\n"
                + "MIME-Version: 1.0\r\n"
                + "Content-Type: text/plain; charset=UTF-8\r\n"
                + "Content-Transfer-Encoding: base64\r\n"
                + "\r\n"
                + encodedBody
                + "\r\n.";
    }

    /**
     * 读取一条完整 SMTP 响应：多行响应的中间行形如 {@code 250-...}，终止行 {@code 250 ...}。
     * 包级可见以便直接单测（用 StringReader 脚本化响应，无需 Socket）。
     */
    static String readSmtpResponse(BufferedReader reader) throws IOException {
        String first = reader.readLine();
        if (first == null) {
            throw new IOException("SMTP 连接已关闭（未收到响应）");
        }
        String code = first.length() >= 3 ? first.substring(0, 3) : first;
        boolean multiline = first.length() > 3 && first.charAt(3) == '-';
        StringBuilder sb = new StringBuilder(first);
        while (multiline) {
            String line = reader.readLine();
            if (line == null) {
                break;
            }
            sb.append("\r\n").append(line);
            multiline = line.length() > 3 && line.startsWith(code) && line.charAt(3) == '-';
        }
        return sb.toString();
    }

    private static void expect(String response, int expectedCode, String step) throws IOException {
        if (response == null || !response.startsWith(String.valueOf(expectedCode))) {
            throw new IOException("SMTP " + step + " 失败，期望 " + expectedCode + "，实际响应："
                    + (response == null ? "<null>" : response.replace("\r\n", " | ")));
        }
    }

    private static String base64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String localHostname() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "localhost";
        }
    }
}
