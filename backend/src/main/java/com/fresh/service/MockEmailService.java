package com.fresh.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 邮件发送 —— 演示模式（默认）：
 * 只记日志不真实投递，避免演示/答辩环境误发邮件或暴露 SMTP 凭证。
 * 配置 {@code email.provider=smtp} 后本类不再生效，改由 {@link SmtpEmailService} 发真实邮件。
 *
 * <p>与 {@link MockSmsService} 同一模式：外部通道默认 mock，真实通道显式开启。</p>
 */
@Service
@ConditionalOnProperty(name = "email.provider", havingValue = "mock", matchIfMissing = true)
public class MockEmailService implements EmailService {

    private static final Logger log = LoggerFactory.getLogger(MockEmailService.class);

    @Override
    public void send(String to, String subject, String content) {
        // 脱敏记录：仅保留首字符与域名，避免完整邮箱进入日志
        log.info("[EMAIL][模拟] 收件={} 主题={} 正文长度={}", mask(to), subject,
                content == null ? 0 : content.length());
    }

    static String mask(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) {
            return "***";
        }
        int at = email.indexOf('@');
        String head = email.substring(0, at);
        String domain = email.substring(at);
        String shown = head.isEmpty() ? "" : head.substring(0, 1);
        return shown + "***" + domain;
    }
}
