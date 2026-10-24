package com.fresh.alert;

import com.fresh.service.SmsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 短信告警通道：把告警文本经 {@link SmsService} 发出。
 *
 * <p>与站内信的关系：站内信是底座通道（本地 DB 写入，始终可用），短信是外部旁路，
 * 需在 {@code alert.channels} 白名单中显式启用，且真实发送还要求
 * {@code sms.provider=tencent} 与腾讯云凭证；演示环境默认 mock（仅日志）。</p>
 *
 * <p>「可扩展接口 → 可调用实现」：SmsService 原面向验证码场景，本通道经其新增的
 * {@link SmsService#notify} 方法复用同一套 Mock / 腾讯云 / cloud-service 实现，无需再造发送链路。</p>
 */
@Component
public class SmsAlertChannel implements AlertChannel {

    /** 单条告警短信正文上限（腾讯云模板参数按段计费，超长无意义） */
    private static final int MAX_TEXT = 180;

    @Autowired
    private SmsService smsService;

    @Override
    public String name() {
        return "sms";
    }

    @Override
    public void send(AlertMessage msg) throws Exception {
        if (msg.getPhone() == null || msg.getPhone().isBlank()) {
            throw new IllegalStateException("短信通道缺少接收手机号（AlertMessage.phone）");
        }
        smsService.notify(msg.getPhone(), buildText(msg));
    }

    /** 组装短信正文：【鲜达生鲜】标题：正文（路由） */
    static String buildText(AlertMessage msg) {
        StringBuilder sb = new StringBuilder("【鲜达生鲜】");
        if (msg.getTitle() != null && !msg.getTitle().isBlank()) {
            sb.append(msg.getTitle().trim());
        }
        if (msg.getContent() != null && !msg.getContent().isBlank()) {
            sb.append("：").append(msg.getContent().trim());
        }
        if (msg.getLink() != null && !msg.getLink().isBlank()) {
            sb.append("（").append(msg.getLink().trim()).append("）");
        }
        String text = sb.toString();
        return text.length() <= MAX_TEXT ? text : text.substring(0, MAX_TEXT);
    }
}
