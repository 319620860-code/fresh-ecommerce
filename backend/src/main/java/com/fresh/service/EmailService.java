package com.fresh.service;

/**
 * 邮件发送服务（可切换发送通道）。
 *
 * <p>默认使用 {@link MockEmailService}（演示模式：仅记日志，不真实投递）；配置
 * {@code email.provider=smtp} 后切换为 {@link SmtpEmailService}（真实 SMTP 发送，
 * 需配置 spring.mail.host/username/password 与 email.from）。</p>
 *
 * <p>当前唯一调用方是告警中心的邮件通道（{@code EmailAlertChannel}）：
 * 外部通知全部经告警派发器扇出，业务代码不直接依赖本接口。</p>
 */
public interface EmailService {

    /**
     * 发送一封纯文本邮件。
     *
     * @param to      收件地址
     * @param subject 主题（由调用方带上业务前缀）
     * @param content 正文
     */
    void send(String to, String subject, String content);
}
