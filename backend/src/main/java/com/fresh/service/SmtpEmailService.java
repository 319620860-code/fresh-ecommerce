package com.fresh.service;

import com.fresh.common.BizException;
import com.fresh.common.MinimalSmtpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 邮件发送 —— 真实 SMTP 通道。
 *
 * <p>配置 {@code email.provider=smtp} 且提供 SMTP 凭证后生效：</p>
 * <ul>
 *   <li>{@code email.smtp.host / port}：SMTP 服务器（默认 465 隐式 SSL）；</li>
 *   <li>{@code email.smtp.username / password}：登录账号与授权码（QQ 邮箱等须用「授权码」而非登录密码）；</li>
 *   <li>{@code email.from}：发件人（缺省取 username）。</li>
 * </ul>
 *
 * <p>发送走 {@link MinimalSmtpClient}（零依赖，见其类注释）。凭证缺失时抛出带指引的
 * {@link BizException}，不会静默失败。</p>
 */
@Service
@ConditionalOnProperty(name = "email.provider", havingValue = "smtp")
public class SmtpEmailService implements EmailService {

    private static final Logger log = LoggerFactory.getLogger(SmtpEmailService.class);

    @Value("${email.smtp.host:}")
    private String host;
    @Value("${email.smtp.port:465}")
    private int port;
    @Value("${email.smtp.username:}")
    private String username;
    @Value("${email.smtp.password:}")
    private String password;
    @Value("${email.smtp.starttls:false}")
    private boolean startTls;
    @Value("${email.from:}")
    private String from;

    /** 无参构造供 Spring 注入；测试用显式构造，避免反射注入 @Value 字段。 */
    public SmtpEmailService() {
    }

    public SmtpEmailService(String host, int port, String username, String password, String from) {
        this(host, port, username, password, false, from);
    }

    public SmtpEmailService(String host, int port, String username, String password,
                            boolean startTls, String from) {
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.startTls = startTls;
        this.from = from;
    }

    @Override
    public void send(String to, String subject, String content) {
        assertConfigured(to);
        String sender = from == null || from.isBlank() ? username : from;
        try {
            createClient(sender).send(to, subject, content);
            log.info("[EMAIL][SMTP] 发送成功 收件={} 主题={}", MockEmailService.mask(to), subject);
        } catch (Exception e) {
            // 告警通道允许抛异常：由 AlertDispatcher 捕获记入派发流水，不影响其他通道
            throw new BizException("邮件发送失败：" + e.getMessage());
        }
    }

    /** 客户端工厂：每次发送新建（连接即用即建）；包级可见便于测试替身。 */
    MinimalSmtpClient createClient(String sender) {
        return new MinimalSmtpClient(host, port, username, password, sender, startTls);
    }

    private void assertConfigured(String to) {
        if (to == null || to.isBlank()) {
            throw new BizException("邮件发送缺少收件地址");
        }
        if (host == null || host.isBlank()) {
            throw new BizException("SMTP 未配置（email.smtp.host），邮件通道不可用");
        }
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new BizException("SMTP 未配置凭证（email.smtp.username/password），邮件通道不可用");
        }
    }
}
