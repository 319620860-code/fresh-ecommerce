package com.fresh.controller;

import com.fresh.common.Result;
import com.fresh.service.CaptchaService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

/**
 * 图形验证码接口（P1-3）：登录页 / 发送验证码前调用，返回一次性 key 与 PNG（base64）。
 * 无 CSRF 顾虑：验证码只读、一次性，不涉及用户状态变更。
 */
@RestController
@RequestMapping("/api/auth")
public class CaptchaController {

    @Autowired
    private CaptchaService captchaService;

    /**
     * 获取图形验证码。
     *
     * @return { key, image }，image 为可直接放入 &lt;img src&gt; 的 data URI
     */
    @GetMapping("/captcha")
    public Result<Map<String, Object>> captcha() {
        String[] kv = captchaService.create();
        Map<String, Object> data = new HashMap<>();
        data.put("key", kv[0]);
        data.put("image", "data:image/png;base64," + kv[1]);
        return Result.success(data);
    }
}
