package com.fresh.alert;

import com.fresh.common.Result;
import com.fresh.entity.User;
import com.fresh.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 内部告警入口：供受信任的后台脚本（如回归失败通知 tests/notify.py）投递告警事件。
 *
 * <p>与业务告警（SLA 超时等）的关系：<b>本类不实现任何发送逻辑</b>，只做鉴权、
 * 补全联系方式，然后交给 {@link AlertDispatcher} 扇出——通道（站内信 / 短信 / 邮件）
 * 的新增与裁剪全部集中在 alert 包，调用方无感。</p>
 *
 * <p>安全约束：</p>
 * <ul>
 *   <li>仅当 {@code alert.internal-token} 配置非空时开放；为空永远 403；</li>
 *   <li>请求头 {@code X-Alert-Token} 必须逐字节相等（常量时间比较）；</li>
 *   <li>路径 /api/internal/** 已在 WebMvcConfig 对 JWT/角色拦截器放行，
 *       认证完全由本类的共享密钥承担，不依赖登录态。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/internal/alerts")
public class InternalAlertController {

    private static final Logger log = LoggerFactory.getLogger(InternalAlertController.class);

    @Autowired
    private AlertDispatcher alertDispatcher;

    @Autowired
    private AlertProperties properties;

    @Autowired
    private UserMapper userMapper;

    /** 告警事件请求体（JSON）。 */
    public static class AlertEventRequest {
        /** 幂等键：同一事件重复投递只会成功一次（event_key + channel 唯一） */
        public String eventKey;
        /** 事件类型，决定哪些通道 supports() 它；缺省 GENERIC */
        public String eventType;
        /** 通知归属用户（站内信收件人）；必填 */
        public Long targetUserId;
        public String title;
        public String content;
        /** 前端跳转链接，如 /merchant/orders */
        public String link;
        /** 联系方式：缺省时按 targetUserId 从用户表补全 */
        public String phone;
        public String email;
    }

    @PostMapping("/dispatch")
    public Result<Map<String, Object>> dispatch(
            @RequestHeader(value = "X-Alert-Token", required = false) String token,
            @RequestBody AlertEventRequest req) {
        // 1) 鉴权：未配置或不匹配一律 403
        String expected = properties.getInternalToken();
        if (expected == null || expected.isBlank()
                || token == null || !constantTimeEquals(expected, token)) {
            log.warn("[ALERT] 内部告警入口鉴权失败（token {}）",
                    token == null ? "缺失" : "不匹配");
            return Result.error(403, "内部告警入口未授权");
        }
        // 2) 参数校验
        if (req == null || req.eventKey == null || req.eventKey.isBlank()) {
            return Result.error(400, "eventKey 不能为空");
        }
        if (req.targetUserId == null) {
            return Result.error(400, "targetUserId 不能为空（站内信收件人）");
        }

        // 3) 补全联系方式（与 SlaAlertServiceImpl 同一套逻辑）
        String phone = req.phone;
        String email = req.email;
        if (phone == null || email == null) {
            User owner = userMapper.selectById(req.targetUserId);
            if (owner != null) {
                if (phone == null) {
                    phone = owner.getPhone();
                }
                if (email == null) {
                    email = owner.getEmail();
                }
            }
        }

        // 4) 派发（AlertDispatcher 全程不抛异常，失败只记流水）
        alertDispatcher.dispatch(AlertMessage.builder()
                .eventKey(req.eventKey)
                .eventType(req.eventType == null || req.eventType.isBlank()
                        ? "GENERIC" : req.eventType)
                .targetUserId(req.targetUserId)
                .phone(phone)
                .email(email)
                .title(req.title)
                .content(req.content)
                .link(req.link)
                .build());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventKey", req.eventKey);
        data.put("targetUserId", req.targetUserId);
        data.put("phoneMasked", mask(phone));
        data.put("emailMasked", mask(email));
        data.put("channels", properties.getChannels());
        log.info("[ALERT] 内部告警已派发 eventKey={} channels={}",
                req.eventKey, properties.getChannels());
        return Result.success(data);
    }

    private static String mask(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        int at = value.indexOf('@');
        if (at > 0) {
            return value.charAt(0) + "***" + value.substring(at);
        }
        return value.length() <= 3 ? "***" : value.substring(0, 3) + "****";
    }

    /** 常量时间比较，避免时序侧信道。 */
    private static boolean constantTimeEquals(String a, String b) {
        if (a.length() != b.length()) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < a.length(); i++) {
            diff |= a.charAt(i) ^ b.charAt(i);
        }
        return diff == 0;
    }
}
