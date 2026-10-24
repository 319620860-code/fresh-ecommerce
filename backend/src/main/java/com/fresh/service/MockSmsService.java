package com.fresh.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 短信验证码 —— 演示模式（默认）：
 * 验证码直接随接口返回 + 打印日志，便于答辩/本地联调，无需真实短信凭证。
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
        log.info("[SMS][模拟] 向 {} 发送 {} 验证码：{}", phone, scene, code);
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
        // 告警短信演示模式：仅打印日志，不真实下发
        log.info("[SMS][模拟] 向 {} 发送通知短信：{}", phone, text);
    }
}
