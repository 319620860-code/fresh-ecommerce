package com.fresh.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 短信验证码 —— 演示模式（默认）：
 * 验证码只进内存存储，<b>不写日志、不打印明文</b>；是否随接口回显由 {@code sms.echo-code}
 * （默认 false）控制，演示/回归需要时显式打开 SMS_ECHO_CODE=true。
 * 配置 {@code sms.provider=tencent} 后本类不再生效，改由 {@link TencentSmsService} 接真实短信。
 */
@Service
@ConditionalOnProperty(name = "sms.provider", havingValue = "mock", matchIfMissing = true)
public class MockSmsService implements SmsService {

    private static final Logger log = LoggerFactory.getLogger(MockSmsService.class);

    @Autowired
    private SmsCodeStore store;

    @Override
    public String send(String phone, String scene) {
        String code = store.newCode(phone, scene);
        // 验证码不落盘：日志只留脱敏手机号与场景，禁止打印明文 code
        log.info("[SMS][模拟] 已向 {} 生成 {} 验证码（明文不入日志；演示回显见 sms.echo-code）",
                com.fresh.common.PiiMask.phone(phone), scene);
        return code;
    }

    @Override
    public boolean check(String phone, String scene, String code) {
        return store.check(phone, scene, code);
    }

    @Override
    public boolean consume(String phone, String scene, String code) {
        return store.consume(phone, scene, code);
    }

    @Override
    public void notify(String phone, String text) {
        // 告警短信演示模式：仅打印日志，不真实下发（手机号脱敏）
        log.info("[SMS][模拟] 向 {} 发送通知短信：{}", com.fresh.common.PiiMask.phone(phone), text);
    }
}
