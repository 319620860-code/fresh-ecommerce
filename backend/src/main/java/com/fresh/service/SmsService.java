package com.fresh.service;

/**
 * 短信验证码服务（可切换发送通道）。
 *
 * <p>三种实现，按 {@code sms.provider} 选择：</p>
 * <ul>
 *   <li>{@code mock}（默认）：{@link MockSmsService}，演示模式直接返回验证码；</li>
 *   <li>{@code tencent}：{@link TencentSmsService}，真实腾讯云短信（需企业资质与凭证）；</li>
 *   <li>{@code cloud}：{@link CloudServiceSmsService}，cloud-service 云端 OTP
 *       （免资质，云端生成/校验；仅验证码场景，不支持通知类短信）。</li>
 * </ul>
 */
public interface SmsService {

    /**
     * 发送验证码。
     *
     * @return 演示模式返回验证码明文；真实短信通道返回 null（验证码只通过短信下发，不返回）。
     */
    String send(String phone, String scene);

    /** 校验验证码（不消耗，用于「多账号同号」时二次确认） */
    boolean check(String phone, String scene, String code);

    /** 校验并消耗（一次性） */
    boolean consume(String phone, String scene, String code);

    /**
     * 发送通知类短信（告警提醒等非验证码场景）。
     *
     * <p>演示模式仅打印日志；{@code tencent} 通道按 {@code sms.tencent.notify-template-id}
     * （缺省回落 {@code sms.tencent.template-id}）模板发送。供告警中心的
     * {@code SmsAlertChannel} 调用，把「可扩展接口」落为「可调用实现」。</p>
     *
     * <p><b>注意</b>：{@code cloud} 通道（cloud-service OTP）不支持通知类短信，调用会抛错，
     * 由派发器记 FAILED 流水——告警通知请以站内信/邮件通道为主。</p>
     */
    void notify(String phone, String text);
}
