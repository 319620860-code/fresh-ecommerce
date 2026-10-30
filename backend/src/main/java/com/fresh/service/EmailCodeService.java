package com.fresh.service;

import com.fresh.common.BizException;
import com.fresh.common.EmailRateLimiter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 邮箱验证码：生成、限流、通过现有邮件通道发送、校验/消费。
 * 收件人可以是任意邮箱域（163/Gmail/Outlook/企业邮箱）；发件人使用 email.provider 配置的邮箱。
 */
@Service
public class EmailCodeService {

    @Autowired
    private EmailService emailService;
    @Autowired
    private EmailCodeStore codeStore;
    @Autowired
    private EmailRateLimiter rateLimiter;

    @Value("${email.provider:mock}")
    private String provider;

    public boolean mock() {
        return "mock".equalsIgnoreCase(provider);
    }

    public SendResult send(String email, String scene) {
        String normalized = EmailCodeStore.normalize(email);
        if (!mock()) {
            String reject = rateLimiter.tryAcquire(normalized);
            if (reject != null) {
                throw new BizException(reject);
            }
        }
        String code = codeStore.newCode(normalized, scene);
        emailService.send(normalized, "【鲜达生鲜】邮箱验证码",
                "您的验证码是 " + code + "，5 分钟内有效。如非本人操作，请忽略本邮件。");
        return new SendResult(mock(), mock() ? code : null);
    }

    public boolean check(String email, String scene, String code) {
        return codeStore.check(email, scene, code);
    }

    public boolean consume(String email, String scene, String code) {
        return codeStore.consume(email, scene, code);
    }

    public record SendResult(boolean mock, String code) {
    }
}
