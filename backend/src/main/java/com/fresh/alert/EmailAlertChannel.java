package com.fresh.alert;

import com.fresh.service.EmailService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 邮件告警通道：外部通知的兜底通道。
 *
 * <p>短信依赖运营商模板与商户资质（腾讯云短信需企业资质），邮件门槛低、成本为零，
 * 因此定位为「兜底」：站内信保证用户一定能看到，邮件保证离开站点也能收到。</p>
 *
 * <p>演示环境默认 {@code email.provider=mock}（仅记日志不投递），配置
 * {@code email.provider=smtp} + SMTP 凭证后真实发送；两者对调用方透明。</p>
 */
@Component
public class EmailAlertChannel implements AlertChannel {

    private static final String SUBJECT_PREFIX = "【鲜达生鲜】";

    @Autowired
    private EmailService emailService;

    @Override
    public String name() {
        return "email";
    }

    @Override
    public void send(AlertMessage msg) throws Exception {
        if (msg.getEmail() == null || msg.getEmail().isBlank()) {
            throw new IllegalStateException("邮件通道缺少接收地址（AlertMessage.email）");
        }
        emailService.send(msg.getEmail(), buildSubject(msg), buildBody(msg));
    }

    static String buildSubject(AlertMessage msg) {
        String title = msg.getTitle() == null || msg.getTitle().isBlank() ? "系统通知" : msg.getTitle().trim();
        return SUBJECT_PREFIX + title;
    }

    static String buildBody(AlertMessage msg) {
        StringBuilder sb = new StringBuilder();
        if (msg.getTitle() != null && !msg.getTitle().isBlank()) {
            sb.append(msg.getTitle().trim()).append("\n\n");
        }
        if (msg.getContent() != null && !msg.getContent().isBlank()) {
            sb.append(msg.getContent().trim()).append("\n\n");
        }
        if (msg.getLink() != null && !msg.getLink().isBlank()) {
            sb.append("查看详情：").append(msg.getLink().trim()).append("\n\n");
        }
        sb.append("本邮件由鲜达生鲜系统自动发送，请勿直接回复。");
        return sb.toString();
    }
}
