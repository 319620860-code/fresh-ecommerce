package com.fresh.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 图形验证码（P1-3 生产加固）：
 * <ul>
 *   <li>生成 4 位无易混字符（去掉 0/O/1/I 等）的验证码并渲染为带干扰线的 PNG（base64 回传前端展示）；</li>
 *   <li>进程内存储，一次性校验、TTL 3 分钟、惰性 + 定时淘汰，避免内存增长；</li>
 *   <li>由 {@code AuthController} 在「发送短信前 / 密码登录连续失败后」调用；仅在真实短信模式
 *       （{@code sms.provider != mock}）强制，演示模式放宽以保持联调顺畅。</li>
 * </ul>
 * 说明：图形验证码是防「机器批量撞库/短信轰炸」的公共防护，独立于短信 OTP；两者叠加构成完整人机校验。
 */
@Service
public class CaptchaService {

    private static final int WIDTH = 120;
    private static final int HEIGHT = 40;
    private static final int CODE_LEN = 4;
    private static final long TTL_MS = 3 * 60 * 1000L;
    // 去掉易混字符 0/O/1/I/L，降低人工识别成本
    private static final String CHARS = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    private static final class Entry {
        final String code;
        final long expireAt;

        Entry(String code, long expireAt) {
            this.code = code;
            this.expireAt = expireAt;
        }
    }

    private final ConcurrentHashMap<String, Entry> store = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    /**
     * 生成一组验证码。
     *
     * @return [key, base64Png]；前端以 {@code data:image/png;base64,<base64>} 渲染
     */
    public String[] create() {
        sweep();
        StringBuilder sb = new StringBuilder(CODE_LEN);
        for (int i = 0; i < CODE_LEN; i++) {
            sb.append(CHARS.charAt(random.nextInt(CHARS.length())));
        }
        String key = UUID.randomUUID().toString();
        store.put(key, new Entry(sb.toString(), System.currentTimeMillis() + TTL_MS));
        return new String[]{key, toBase64Png(sb.toString())};
    }

    /** 校验并一次性消费（大小写不敏感、忽略首尾空格）；错误/过期/不存在均返回 false。 */
    public boolean verify(String key, String input) {
        if (key == null || input == null || input.isBlank()) {
            return false;
        }
        Entry e = store.get(key);
        if (e == null) {
            return false;
        }
        if (System.currentTimeMillis() > e.expireAt) {
            store.remove(key);
            return false;
        }
        boolean ok = e.code.equalsIgnoreCase(input.trim());
        store.remove(key); // 一次性：无论对错都消费，防重放
        return ok;
    }

    /** 惰性淘汰过期项。 */
    private void sweep() {
        long now = System.currentTimeMillis();
        store.entrySet().removeIf(en -> now > en.getValue().expireAt);
    }

    /** 定时兜底淘汰，防止 key 未被消费时长期驻留。 */
    @Scheduled(fixedDelay = 600000)
    public void scheduledSweep() {
        sweep();
    }

    private String toBase64Png(String code) {
        BufferedImage img = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            // 背景
            g.setColor(new Color(244, 248, 244));
            g.fillRect(0, 0, WIDTH, HEIGHT);
            // 干扰线
            for (int i = 0; i < 6; i++) {
                g.setColor(new Color(120 + random.nextInt(60), 150 + random.nextInt(50), 120 + random.nextInt(40)));
                int x1 = random.nextInt(WIDTH), y1 = random.nextInt(HEIGHT);
                int x2 = random.nextInt(WIDTH), y2 = random.nextInt(HEIGHT);
                g.drawLine(x1, y1, x2, y2);
            }
            // 干扰点
            for (int i = 0; i < 30; i++) {
                g.setColor(new Color(140 + random.nextInt(80), 160 + random.nextInt(70), 130 + random.nextInt(60)));
                g.fillRect(random.nextInt(WIDTH), random.nextInt(HEIGHT), 2, 2);
            }
            // 字符（轻微随机纵向偏移 + 绿色系，贴合品牌）
            g.setFont(new Font("Arial", Font.BOLD, 26));
            for (int i = 0; i < code.length(); i++) {
                g.setColor(new Color(24 + random.nextInt(30), 96 + random.nextInt(40), 44 + random.nextInt(26)));
                int x = 14 + i * 25;
                int y = 26 + random.nextInt(7);
                g.drawString(String.valueOf(code.charAt(i)), x, y);
            }
        } finally {
            g.dispose();
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(img, "png", bos);
            return Base64.getEncoder().encodeToString(bos.toByteArray());
        } catch (IOException e) {
            throw new IllegalStateException("生成图形验证码失败", e);
        }
    }
}
