package com.fresh.iot;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * 极简 MQTT 3.1.1 客户端（零第三方依赖，毕设 IoT 温度上报桥接专用）。
 *
 * <p>公网 Maven 镜像（阿里云等）缺失 Paho 制品，故自实现订阅端所需最小报文集：
 * CONNECT / CONNACK / SUBSCRIBE / SUBACK / PINGREQ / PINGRESP / PUBLISH(QoS0)。</p>
 *
 * <ul>
 *   <li>单守护线程：阻塞读 + 1 秒读超时轮询，兼顾心跳计时；</li>
 *   <li>clean session、keepalive 60s、心跳 30s；</li>
 *   <li>连接失败/断开由 {@link #isAlive()} 反映，调用方负责重建重连；</li>
 *   <li>线程安全：仅 start() 所在线程读写 socket，消息经 handler 回调抛出。</li>
 * </ul>
 */
public class MinimalMqttClient {

    private final String host;
    private final int port;
    private final String clientId;
    private final String topicFilter;
    private final BiConsumer<String, byte[]> messageHandler;

    private final AtomicBoolean alive = new AtomicBoolean(false);
    private Socket socket;
    private OutputStream out;
    private int packetId = 1;

    public MinimalMqttClient(String host, int port, String clientId, String topicFilter,
                             BiConsumer<String, byte[]> messageHandler) {
        this.host = host;
        this.port = port;
        this.clientId = clientId;
        this.topicFilter = topicFilter;
        this.messageHandler = messageHandler;
    }

    /** 启动（异步）：连接 → CONNECT → 等 CONNACK → SUBSCRIBE → 进入读循环 */
    public void start() {
        alive.set(true); // 运行意愿置位：读循环/心跳以其为条件，异常退出时置回 false
        Thread t = new Thread(this::run, "minimal-mqtt-" + clientId);
        t.setDaemon(true);
        t.start();
    }

    public boolean isAlive() {
        return alive.get();
    }

    /** 优雅关闭：发 DISCONNECT 并关闭连接（可重复调用） */
    public void close() {
        alive.set(false);
        try {
            if (out != null) {
                out.write(new byte[]{(byte) 0xE0, 0x00}); // DISCONNECT
                out.flush();
            }
        } catch (Exception ignored) {
        } finally {
            closeQuietly();
        }
    }

    private void run() {
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port), 8000);
            s.setSoTimeout(1000); // 读超时 1s：超时不算断线，用于心跳计时
            socket = s;
            out = s.getOutputStream();
            sendConnect();
            DataInputStream in = new DataInputStream(s.getInputStream());
            long lastPing = System.currentTimeMillis();
            while (alive.get()) {
                try {
                    int first = in.read();
                    if (first == -1) {
                        throw new EOFException("broker closed");
                    }
                    int remaining = readRemainingLength(in);
                    byte[] body = new byte[remaining];
                    in.readFully(body);
                    int type = first >>> 4;
                    if (type == 2) { // CONNACK：连接已建立，订阅主题
                        sendSubscribe(topicFilter);
                    } else if (type == 3) { // PUBLISH
                        int qos = (first >> 1) & 0x03;
                        int offset = 0;
                        int tl = ((body[0] & 0xFF) << 8) | (body[1] & 0xFF);
                        offset = 2 + tl;
                        String topic = new String(body, 2, tl, StandardCharsets.UTF_8);
                        if (qos > 0) {
                            offset += 2; // 跳过 packetId（本实现按 QoS0 订阅，防御性处理）
                        }
                        byte[] payload = Arrays.copyOfRange(body, offset, body.length);
                        messageHandler.accept(topic, payload);
                    }
                    // PINGRESP(13) / SUBACK(9) 等直接忽略
                } catch (SocketTimeoutException ste) {
                    // 无数据：落心跳计时分支
                }
                long now = System.currentTimeMillis();
                if (now - lastPing > 30_000) {
                    synchronized (this) {
                        if (out != null) {
                            out.write(new byte[]{(byte) 0xC0, 0x00}); // PINGREQ
                            out.flush();
                        }
                    }
                    lastPing = now;
                }
            }
        } catch (Exception e) {
            // 连接失败或读中断：标记失活，由调用方重建
        } finally {
            alive.set(false);
            closeQuietly();
        }
    }

    private void sendConnect() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        writeString(b, "MQTT");      // 协议名
        b.write(4);                  // 协议级别 4 = MQTT 3.1.1
        b.write(0x02);               // flags：Clean Session
        b.write(0);
        b.write(60);                 // Keep Alive 60s
        writeString(b, clientId);
        byte[] body = b.toByteArray();
        synchronized (this) {
            out.write(0x10); // CONNECT
            writeRemainingLength(out, body.length);
            out.write(body);
            out.flush();
        }
    }

    private void sendSubscribe(String topicFilter) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0);
        b.write(packetId++);         // Packet Identifier
        writeString(b, topicFilter);
        b.write(0);                  // 订阅 QoS 0
        byte[] body = b.toByteArray();
        synchronized (this) {
            out.write(0x82); // SUBSCRIBE
            writeRemainingLength(out, body.length);
            out.write(body);
            out.flush();
        }
    }

    private static void writeString(ByteArrayOutputStream b, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        b.write((bytes.length >>> 8) & 0xFF);
        b.write(bytes.length & 0xFF);
        b.write(bytes);
    }

    private static void writeRemainingLength(OutputStream out, int len) throws IOException {
        int v = len;
        do {
            int digit = v % 128;
            v /= 128;
            if (v > 0) {
                digit |= 0x80;
            }
            out.write(digit);
        } while (v > 0);
    }

    private static int readRemainingLength(DataInputStream in) throws IOException {
        int multiplier = 1;
        int value = 0;
        int digit;
        do {
            digit = in.read();
            if (digit == -1) {
                throw new EOFException("eof in remaining length");
            }
            value += (digit & 0x7F) * multiplier;
            multiplier *= 128;
            if (multiplier > 128 * 128 * 128) {
                throw new IOException("malformed remaining length");
            }
        } while ((digit & 0x80) != 0);
        return value;
    }

    private void closeQuietly() {
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (Exception ignored) {
        }
    }
}
