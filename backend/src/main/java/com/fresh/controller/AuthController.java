package com.fresh.controller;

import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.entity.User;
import com.fresh.service.UserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 认证接口：注册 / 登录 / 当前登录用户信息。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    @Autowired
    private UserService userService;

    @Autowired
    private com.fresh.service.InviteService inviteService;

    @Autowired
    private com.fresh.service.SmsService smsService;

    @Autowired
    private com.fresh.service.EmailCodeService emailCodeService;

    @Autowired
    private com.fresh.common.TokenBlacklist tokenBlacklist;

    @Autowired
    private com.fresh.service.CaptchaService captchaService;

    @Autowired
    private com.fresh.common.SmsRateLimiter smsRateLimiter;

    @Autowired
    private com.fresh.service.CouponService couponService;

    /** 短信通道：mock=演示模式（回显验证码、放宽频控/图形码）；其它=真实短信（强制加固） */
    @Value("${sms.provider:mock}")
    private String smsProvider;

    /** 密码登录连续失败计数（P1-3）：达到阈值后要求图形验证码，登录成功即清零 */
    private static final int LOGIN_CAPTCHA_THRESHOLD = 3;
    /**
     * 失败计数必须是有界 + 会过期的：原实现只在登录成功时 remove，
     * 随机用户名刷失败即可让 Map 无限增长（内存泄漏型 DoS），
     * 且「换一个用户名就绕过图形验证码阈值」。现在用户名与来源 IP 各记一份：
     * 单账号计数防撞库，IP 计数防换号刷；TTL 到期自动失效，超上限强制清理。
     */
    private static final long LOGIN_FAIL_TTL_MS = 30L * 60_000L;
    private static final int LOGIN_FAIL_MAX_ENTRIES = 10_000;
    private static final ConcurrentHashMap<String, LoginFail> LOGIN_FAIL_BY_USER = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, LoginFail> LOGIN_FAIL_BY_IP = new ConcurrentHashMap<>();

    private record LoginFail(int count, long at) {
    }

    private static void recordLoginFail(ConcurrentHashMap<String, LoginFail> map, String key) {
        long now = System.currentTimeMillis();
        map.merge(key, new LoginFail(1, now), (old, add) -> new LoginFail(old.count() + 1, now));
        if (map.size() > LOGIN_FAIL_MAX_ENTRIES) {
            map.entrySet().removeIf(e -> now - e.getValue().at() > LOGIN_FAIL_TTL_MS);
            if (map.size() > LOGIN_FAIL_MAX_ENTRIES) {
                map.clear(); // 极端刷量下保内存，不保计数
            }
        }
    }

    private static int loginFailCount(ConcurrentHashMap<String, LoginFail> map, String key) {
        LoginFail r = map.get(key);
        if (r == null) {
            return 0;
        }
        if (System.currentTimeMillis() - r.at() > LOGIN_FAIL_TTL_MS) {
            map.remove(key, r);
            return 0;
        }
        return r.count();
    }

    private static String clientIp(jakarta.servlet.http.HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    /** 注册 */
    /** 注册（支持消费者 / 商家入驻；商家入驻自动创建待审核店铺档案） */
    @PostMapping("/register")
    public Result<Long> register(@RequestBody @Valid RegisterForm form) {
        // 邀请码先校验（非法邀请码直接拒绝注册），注册成功后绑定并发双向积分
        Long inviterId = null;
        if (form.getInviteCode() != null && !form.getInviteCode().trim().isEmpty()) {
            inviterId = inviteService.resolveInviter(form.getInviteCode());
        }
        Long userId = userService.register(
                form.getUsername(), form.getPassword(), form.getNickname(), form.getPhone(),
                form.getRole(), form.getShopName());
        if (inviterId != null) {
            inviteService.bind(inviterId, userId, form.getInviteCode());
        }
        // 冷启动：注册即自动发放新人券（幂等，失败不影响注册结果）
        try {
            couponService.grantNewbieCoupons(userId);
        } catch (Exception ignore) {
            // 新人营销失败不阻断注册
        }
        return Result.success(userId);
    }

    /** 登录：返回 JWT + 脱敏后的用户信息 */
    @PostMapping("/login")
    public Result<Map<String, Object>> login(@RequestBody @Valid LoginForm form,
                                             jakarta.servlet.http.HttpServletRequest request) {
        boolean mock = "mock".equals(smsProvider);
        String un = form.getUsername() == null ? "" : form.getUsername();
        String ip = clientIp(request);
        // P1-3：连续失败达到阈值后要求图形验证码（防撞库）；成功即清零。仅真实短信模式强制。
        if (!mock) {
            int byUser = loginFailCount(LOGIN_FAIL_BY_USER, un);
            int byIp = loginFailCount(LOGIN_FAIL_BY_IP, ip);
            if (byUser >= LOGIN_CAPTCHA_THRESHOLD || byIp >= LOGIN_CAPTCHA_THRESHOLD) {
                if (!captchaService.verify(form.getCaptchaKey(), form.getCaptchaCode())) {
                    throw new com.fresh.common.BizException("图形验证码错误，请重新输入");
                }
            }
        }
        String token;
        try {
            token = userService.login(form.getUsername(), form.getPassword());
        } catch (RuntimeException e) {
            if (!mock) {
                recordLoginFail(LOGIN_FAIL_BY_USER, un);
                recordLoginFail(LOGIN_FAIL_BY_IP, ip);
            }
            throw e;
        }
        LOGIN_FAIL_BY_USER.remove(un);
        // 与 userService.login 同口径解析用户（支持手机号登录），否则手机号登录会 NPE 500
        User user = userService.getByUsernameOrPhone(form.getUsername());
        if (user == null) {
            throw new com.fresh.common.BizException("用户名或密码错误");
        }
        Map<String, Object> data = new HashMap<>();
        data.put("token", token);
        data.put("user", toVO(user));
        return Result.success(data);
    }

    /** 当前登录用户信息（需 JWT） */
    @GetMapping("/profile")
    public Result<Map<String, Object>> profile() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new com.fresh.common.BizException("未登录");
        }
        User user = userService.getById(userId);
        if (user == null) {
            throw new com.fresh.common.BizException("用户不存在");
        }
        return Result.success(toVO(user));
    }

    /** 登出：吊销当前账号全部在飞令牌（主动下线，应对盗号场景；JWT 无状态，靠黑名单实现即时失效） */
    @PostMapping("/logout")
    public Result<Void> logout() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new com.fresh.common.BizException("未登录");
        }
        tokenBlacklist.revokeUser(userId);
        return Result.success(null);
    }

    /** 脱敏：密码等敏感字段绝不下发前端 */
    private Map<String, Object> toVO(User user) {
        Map<String, Object> vo = new HashMap<>();
        vo.put("id", user.getId());
        vo.put("username", user.getUsername());
        vo.put("nickname", user.getNickname());
        vo.put("phone", user.getPhone());
        vo.put("email", user.getEmail());
        vo.put("avatar", user.getAvatar());
        vo.put("role", user.getRole());
        return vo;
    }

    /** 手机号脱敏：138****0001，避免演示接口直接回显明文手机号 */
    private String maskPhone(String phone) {
        if (phone == null || phone.length() != 11) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }

    private static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private String maskEmail(String email) {
        if (email == null) {
            return "***";
        }
        int at = email.indexOf('@');
        if (at <= 0 || at == email.length() - 1) {
            return "***";
        }
        return email.charAt(0) + "***" + email.substring(at);
    }

    /** 从未注册邮箱生成合法用户名（4-20 字符，只保留字母/数字/下划线/中文） */
    private String emailUsername(String email) {
        int at = email.indexOf('@');
        String local = at > 0 ? email.substring(0, at) : "user";
        local = local.replaceAll("[^A-Za-z0-9_\\u4e00-\\u9fa5]", "_");
        if (local.isBlank()) {
            local = "user";
        }
        if (local.length() > 10) {
            local = local.substring(0, 10);
        }
        String base = "email_" + local;
        if (base.length() > 20) {
            base = base.substring(0, 20);
        }
        if (base.length() < 4) {
            base = "email_user";
        }
        String name = base;
        int i = 0;
        while (userService.getByUsername(name) != null) {
            String suffix = "_" + (System.currentTimeMillis() % 1000 + i);
            int max = 20 - suffix.length();
            name = (base.length() > max ? base.substring(0, max) : base) + suffix;
            i++;
        }
        return name;
    }

    // ---------- 短信验证码 ----------

    /** mock 通道只允许消费者账号：验证码在响应体回显，特权账号（可猜手机号）不得走免密登录/重置 */
    private void rejectPrivilegedSms(String phone) {
        if (phone == null || !"mock".equals(smsProvider)) {
            return;
        }
        List<User> owners = userService.listByPhone(phone);
        boolean privileged = owners.stream().anyMatch(u ->
                "ADMIN".equals(u.getRole()) || "MERCHANT".equals(u.getRole()));
        if (privileged) {
            throw new com.fresh.common.BizException(
                    "演示模式仅支持消费者账号使用短信验证码，管理员/商家请使用密码登录");
        }
    }

    /** 发送验证码（演示模式直接返回验证码，生产只发短信） */
    /** 短信通道策略（前端据此决定是否展示图形码；不暴露任何凭证） */
    @GetMapping("/sms/config")
    public Result<Map<String, Object>> smsConfig() {
        boolean mock = "mock".equals(smsProvider);
        Map<String, Object> data = new HashMap<>();
        data.put("provider", smsProvider);
        data.put("mock", mock);
        data.put("captchaRequired", !mock);
        return Result.success(data);
    }

    @PostMapping("/sms/send")
    public Result<Map<String, Object>> smsSend(@RequestBody @Valid SmsSendForm form) {
        // 找回密码场景强绑定：若传入 userId，则验证码发往该账号「绑定手机号」，而非调用方随意填写的手机号，
        // 杜绝攻击者「用自己的手机号接收验证码、却重置他人账号」的越权路径（见 BUG-01 后续建议）。
        String phone = form.getPhone();
        if ("RESET".equals(form.getScene()) && form.getUserId() != null) {
            User u = userService.getById(form.getUserId());
            if (u == null) {
                throw new com.fresh.common.BizException("账号不存在");
            }
            phone = u.getPhone();
        }
        // RESET 场景在发码时即校验已注册，避免用户走完验证码流程后才在提交步报「未注册」
        if ("RESET".equals(form.getScene()) && userService.listByPhone(phone).isEmpty()) {
            throw new com.fresh.common.BizException("该手机号未注册");
        }
        boolean mock = "mock".equals(smsProvider);
        // 演示模式回显验证码，等价于「知道手机号即可登录/重置」。特权账号手机号来自演示种子、
        // 极易被猜到（如 admin=13800000001），因此 mock 通道的免密场景只对消费者账号开放。
        // CHANGE/BIND 需登录态，正常放行。
        if (mock && ("LOGIN".equals(form.getScene()) || "RESET".equals(form.getScene()))) {
            rejectPrivilegedSms(phone);
        }
        // ---------- 生产加固（仅真实短信模式生效；演示模式放宽以保持联调/测试顺畅） ----------
        if (!mock) {
            // P1-3 图形验证码：公共场景（未登录可达的登录/找回）强制，防机器批量撞库与短信轰炸。
            // 登录态的 CHANGE / BIND 由 JWT 兜底，不强依赖图形码。
            if ("LOGIN".equals(form.getScene()) || "RESET".equals(form.getScene())) {
                if (!captchaService.verify(form.getCaptchaKey(), form.getCaptchaCode())) {
                    throw new com.fresh.common.BizException("图形验证码错误，请重新输入");
                }
            }
            // P1-1 发送频控：同一手机号窗口限流 + 每日上限，防短信轰炸 / 烧短信费。
            String reject = smsRateLimiter.tryAcquire(phone);
            if (reject != null) {
                throw new com.fresh.common.BizException(reject);
            }
        }

        String code = smsService.send(phone, form.getScene());
        Map<String, Object> data = new HashMap<>();
        data.put("mock", mock);
        data.put("expireSeconds", 300);
        data.put("phone", maskPhone(phone)); // 仅回显脱敏手机号，便于演示确认
        // P0-1：仅演示模式回显明文验证码；真实短信模式下验证码只经短信下发，绝不出现在响应体，
        // 否则攻击者可直接从响应读取 OTP 重置他人密码（账户接管）。
        if (mock) {
            data.put("code", code);
        }
        return Result.success(data);
    }

    // ---------- 邮箱验证码 ----------

    /** 邮箱通道策略（前端据此决定是否展示图形码；收件人可为任意邮箱域） */
    @GetMapping("/email/config")
    public Result<Map<String, Object>> emailConfig() {
        boolean mock = emailCodeService.mock();
        Map<String, Object> data = new HashMap<>();
        data.put("provider", mock ? "mock" : "smtp");
        data.put("mock", mock);
        data.put("enabled", true);
        data.put("captchaRequired", !mock);
        return Result.success(data);
    }

    /** 发送邮箱验证码（真实 SMTP 模式下 LOGIN 场景强制图形码 + 邮箱频控） */
    @PostMapping("/email/send")
    public Result<Map<String, Object>> emailSend(@RequestBody @Valid EmailSendForm form) {
        String scene = form.getScene() == null ? "LOGIN"
                : form.getScene().trim().toUpperCase(java.util.Locale.ROOT);
        if (!"LOGIN".equals(scene) && !"BIND".equals(scene)) {
            throw new com.fresh.common.BizException("不支持的邮箱验证码场景");
        }
        boolean mock = emailCodeService.mock();
        // 未登录可达的 LOGIN 场景强制图形码；BIND 由后续 JWT 绑定接口兜底，与短信口径一致
        if (!mock && "LOGIN".equals(scene)) {
            if (!captchaService.verify(form.getCaptchaKey(), form.getCaptchaCode())) {
                throw new com.fresh.common.BizException("图形验证码错误，请重新输入");
            }
        }
        com.fresh.service.EmailCodeService.SendResult sent = emailCodeService.send(form.getEmail(), scene);
        Map<String, Object> data = new HashMap<>();
        data.put("mock", sent.mock());
        data.put("expireSeconds", 300);
        data.put("email", maskEmail(form.getEmail()));
        // 仅演示模式回显验证码；真实 SMTP 模式下验证码只经邮件下发
        if (sent.mock()) {
            data.put("code", sent.code());
        }
        return Result.success(data);
    }

    /** 邮箱验证码登录：已绑定邮箱的消费者直接登录；未注册邮箱验证通过后自动注册 */
    @PostMapping("/email/login")
    public Result<Map<String, Object>> emailLogin(@RequestBody @Valid EmailLoginForm form) {
        String email = normalizeEmail(form.getEmail());
        if (!emailCodeService.check(email, "LOGIN", form.getCode())) {
            throw new com.fresh.common.BizException("验证码错误或已过期");
        }
        List<User> owners = userService.listByEmail(email);
        if (owners.isEmpty()) {
            String username = emailUsername(email);
            String initialPwd = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            Long newId = userService.registerWithEmail(username, initialPwd, "邮箱用户", email);
            emailCodeService.consume(email, "LOGIN", form.getCode());
            User created = userService.getById(newId);
            Map<String, Object> auto = new HashMap<>();
            auto.put("registered", true);
            auto.put("generatedUsername", username);
            auto.put("token", userService.tokenFor(created));
            auto.put("user", toVO(created));
            return Result.success(auto);
        }
        // 邮箱验证码只对消费者开放；管理员/商家邮箱不得借此免密登录（防特权账号接管）
        List<User> users = owners.stream().filter(u -> "USER".equals(u.getRole())).toList();
        if (users.isEmpty()) {
            throw new com.fresh.common.BizException("该邮箱账号暂不支持验证码登录，请使用密码登录");
        }
        if (users.size() > 1) {
            throw new com.fresh.common.BizException("该邮箱关联多个账号，请使用密码登录");
        }
        User u = users.get(0);
        if (u.getStatus() == null || u.getStatus() != 1) {
            throw new com.fresh.common.BizException("账号已被禁用或注销");
        }
        emailCodeService.consume(email, "LOGIN", form.getCode());
        Map<String, Object> data = new HashMap<>();
        data.put("token", userService.tokenFor(u));
        data.put("user", toVO(u));
        return Result.success(data);
    }

    /** 绑定/更换邮箱（登录态；验证码发往待绑定邮箱，邮箱唯一） */
    @PostMapping("/email/bind")
    public Result<Map<String, Object>> bindEmail(@RequestBody @Valid EmailBindForm form) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new com.fresh.common.BizException("未登录");
        }
        String email = normalizeEmail(form.getEmail());
        List<User> owners = userService.listByEmail(email);
        if (owners.stream().anyMatch(u -> !u.getId().equals(userId))) {
            throw new com.fresh.common.BizException("该邮箱已被其他账号绑定");
        }
        if (!emailCodeService.consume(email, "BIND", form.getCode())) {
            throw new com.fresh.common.BizException("验证码错误或已过期");
        }
        userService.bindEmail(userId, email);
        Map<String, Object> data = new HashMap<>();
        data.put("bound", true);
        data.put("email", maskEmail(email));
        return Result.success(data);
    }

    /** 验证码登录：单账号直接登录；多账号同号时返回候选列表 */
    @PostMapping("/sms/login")
    public Result<Map<String, Object>> smsLogin(@RequestBody @Valid SmsLoginForm form) {
        if (!smsService.check(form.getPhone(), "LOGIN", form.getCode())) {
            throw new com.fresh.common.BizException("验证码错误或已过期");
        }
        List<User> users = userService.listByPhone(form.getPhone());
        if (!users.isEmpty()) {
            rejectPrivilegedSms(form.getPhone());
        }
        if (users.isEmpty()) {
            // 验证码登录即注册：未注册手机号校验通过后自动创建消费者账号（主流 App 通用模式）
            String username = "sms_" + form.getPhone();
            if (userService.getByUsername(username) != null) {
                username = username + "_" + (System.currentTimeMillis() % 10000);
            }
            // 随机初始密码：该账号走验证码登录，如需账号密码可后续用「找回密码」设置
            String initialPwd = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            Long newId = userService.register(username, initialPwd,
                    "用户" + form.getPhone().substring(7), form.getPhone(), "USER", null);
            smsService.consume(form.getPhone(), "LOGIN", form.getCode());
            User created = userService.getById(newId);
            // 冷启动：验证码注册即自动发放新人券（幂等，失败不影响注册）
            int newbieCoupons = 0;
            try {
                newbieCoupons = couponService.grantNewbieCoupons(newId);
            } catch (Exception ignore) {
                // 新人营销失败不阻断注册
            }
            Map<String, Object> auto = new HashMap<>();
            auto.put("registered", true);
            auto.put("generatedUsername", username);
            auto.put("newbieCoupons", newbieCoupons);
            auto.put("token", userService.tokenFor(created));
            auto.put("user", toVO(created));
            return Result.success(auto);
        }
        Map<String, Object> data = new HashMap<>();
        if (users.size() == 1) {
            smsService.consume(form.getPhone(), "LOGIN", form.getCode());
            User u = users.get(0);
            data.put("token", userService.tokenFor(u));
            data.put("user", toVO(u));
        } else {
            data.put("needSelect", true);
            data.put("candidates", users.stream().map(u -> {
                Map<String, Object> c = new HashMap<>();
                c.put("id", u.getId());
                c.put("username", u.getUsername());
                c.put("nickname", u.getNickname());
                c.put("role", u.getRole());
                return c;
            }).toList());
        }
        return Result.success(data);
    }

    /** 验证码登录确认（多账号同号时选定账号） */
    @PostMapping("/sms/login/confirm")
    public Result<Map<String, Object>> smsLoginConfirm(@RequestBody @Valid SmsLoginConfirmForm form) {
        if (!smsService.consume(form.getPhone(), "LOGIN", form.getCode())) {
            throw new com.fresh.common.BizException("验证码错误或已过期");
        }
        User u = userService.getById(form.getUserId());
        if (u == null || !form.getPhone().equals(u.getPhone())) {
            throw new com.fresh.common.BizException("账号与手机号不匹配");
        }
        rejectPrivilegedSms(form.getPhone());
        Map<String, Object> data = new HashMap<>();
        data.put("token", userService.tokenFor(u));
        data.put("user", toVO(u));
        return Result.success(data);
    }

    /** 验证码找回密码：单账号直接重置；多账号同号时返回候选列表 */
    @PostMapping("/sms/reset")
    public Result<Map<String, Object>> smsReset(@RequestBody @Valid SmsResetForm form) {
        if (!smsService.check(form.getPhone(), "RESET", form.getCode())) {
            throw new com.fresh.common.BizException("验证码错误或已过期");
        }
        List<User> users = userService.listByPhone(form.getPhone());
        if (users.isEmpty()) {
            throw new com.fresh.common.BizException("该手机号未注册");
        }
        rejectPrivilegedSms(form.getPhone());
        Map<String, Object> data = new HashMap<>();
        if (users.size() == 1) {
            smsService.consume(form.getPhone(), "RESET", form.getCode());
            userService.resetPassword(users.get(0).getId(), form.getNewPassword());
            data.put("reset", true);
        } else {
            data.put("needSelect", true);
            data.put("candidates", users.stream().map(u -> {
                Map<String, Object> c = new HashMap<>();
                c.put("id", u.getId());
                c.put("username", u.getUsername());
                c.put("nickname", u.getNickname());
                c.put("role", u.getRole());
                return c;
            }).toList());
        }
        return Result.success(data);
    }

    /** 验证码找回密码确认（多账号同号时选定账号） */
    @PostMapping("/sms/reset/confirm")
    public Result<Map<String, Object>> smsResetConfirm(@RequestBody @Valid SmsResetConfirmForm form) {
        if (!smsService.consume(form.getPhone(), "RESET", form.getCode())) {
            throw new com.fresh.common.BizException("验证码错误或已过期");
        }
        // 强绑定（防账号接管）：验证码只证明「手机号归属」，被重置账号必须是该验证码所发往手机号
        // 绑定的账号，而非请求中任意传入的 userId。手机号已在演示数据中唯一化，可唯一定位账号。
        // 即便攻击者传入 victim 的 userId，只要其手机号与验证码手机号不一致即被拒绝。
        List<User> owners = userService.listByPhone(form.getPhone());
        if (owners.isEmpty()) {
            throw new com.fresh.common.BizException("账号与手机号不匹配");
        }
        User target = owners.size() == 1 ? owners.get(0)
                : owners.stream().filter(u -> u.getId().equals(form.getUserId()))
                        .findFirst().orElseThrow(() -> new com.fresh.common.BizException("账号与手机号不匹配"));
        // 双因子：调用方同时传入 userId 时必须与手机号绑定账号一致，杜绝越权传入
        if (form.getUserId() != null && !form.getUserId().equals(target.getId())) {
            throw new com.fresh.common.BizException("账号与手机号不匹配");
        }
        rejectPrivilegedSms(form.getPhone());
        userService.resetPassword(target.getId(), form.getNewPassword());
        return Result.success(Map.of("reset", true));
    }

    /** 修改密码（登录态，验证码发到当前账号手机号） */
    @PostMapping("/sms/change")
    public Result<Map<String, Object>> smsChange(@RequestBody @Valid SmsChangeForm form) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new com.fresh.common.BizException("未登录");
        }
        User u = userService.getById(userId);
        if (u == null) {
            throw new com.fresh.common.BizException("账号不存在");
        }
        if (!smsService.consume(u.getPhone(), "CHANGE", form.getCode())) {
            throw new com.fresh.common.BizException("验证码错误或已过期");
        }
        userService.changePassword(userId, form.getNewPassword());
        return Result.success(Map.of("changed", true));
    }

    /** 绑定/更换手机号（登录态，验证码发到待绑定的「新手机号」，防误绑） */
    @PostMapping("/phone/bind")
    public Result<Map<String, Object>> bindPhone(@RequestBody @Valid PhoneBindForm form) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new com.fresh.common.BizException("未登录");
        }
        if (!smsService.consume(form.getPhone(), "BIND", form.getCode())) {
            throw new com.fresh.common.BizException("验证码错误或已过期");
        }
        userService.bindPhone(userId, form.getPhone());
        User updated = userService.getById(userId);
        Map<String, Object> data = new HashMap<>();
        data.put("bound", true);
        data.put("phone", maskPhone(updated.getPhone()));
        return Result.success(data);
    }

    /**
     * 注销账号（P3-4，个保法「删除权」）。
     *
     * <p>需当前密码二次确认；有进行中订单会被拒绝。成功后手机号释放、用户名匿名化、
     * 全部在飞令牌立即吊销——本接口返回后同一 token 无法再访问任何接口。</p>
     */
    @PostMapping("/deactivate")
    public Result<Void> deactivate(@RequestBody(required = false) Map<String, String> body) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new com.fresh.common.BizException("未登录");
        }
        String password = body == null ? null : body.get("password");
        // 凭证二选一：登录密码，或「登录密码」卡片发出的 CHANGE 短信验证码——
        // 验证码注册账号的初始密码是随机的，若只认密码则此类账号永远无法注销（死胡同）
        boolean smsCred = false;
        if (password != null && !password.isEmpty()) {
            User u = userService.getById(userId);
            if (u != null && u.getPhone() != null && !u.getPhone().isEmpty()) {
                smsCred = smsService.consume(u.getPhone(), "CHANGE", password);
            }
        }
        if (smsCred) {
            userService.deactivateBySms(userId);
        } else {
            userService.deactivate(userId, password);
        }
        return Result.success();
    }

    @Data
    public static class SmsSendForm {
        @NotBlank(message = "手机号不能为空")
        @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
        private String phone;

        @NotBlank(message = "场景不能为空")
        private String scene; // LOGIN / RESET / CHANGE / BIND

        /** 仅 RESET 场景使用：明确要找回的账号，验证码将发往该账号绑定手机号（强绑定，防越权发码） */
        private Long userId;

        /** 图形验证码 key（来自 /auth/captcha；真实短信模式的 LOGIN/RESET 场景强制） */
        private String captchaKey;

        /** 图形验证码内容 */
        private String captchaCode;
    }

    @Data
    public static class SmsLoginForm {
        @NotBlank(message = "手机号不能为空")
        @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
        private String phone;

        @NotBlank(message = "验证码不能为空")
        private String code;
    }

    @Data
    public static class SmsLoginConfirmForm {
        @NotBlank(message = "手机号不能为空")
        private String phone;

        @NotBlank(message = "验证码不能为空")
        private String code;

        @NotNull(message = "请选择账号")
        private Long userId;
    }

    @Data
    public static class SmsResetForm {
        @NotBlank(message = "手机号不能为空")
        @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
        private String phone;

        @NotBlank(message = "验证码不能为空")
        private String code;

        @NotBlank(message = "新密码不能为空")
        @Size(min = 6, max = 20, message = "密码长度需为 6-20 个字符")
        private String newPassword;
    }

    @Data
    public static class SmsResetConfirmForm {
        @NotBlank(message = "手机号不能为空")
        private String phone;

        @NotBlank(message = "验证码不能为空")
        private String code;

        /** 可选：与验证码手机号绑定账号双重校验；不传则直接以手机号绑定账号为准 */
        private Long userId;

        @NotBlank(message = "新密码不能为空")
        @Size(min = 6, max = 20, message = "密码长度需为 6-20 个字符")
        private String newPassword;
    }

    @Data
    public static class PhoneBindForm {
        @NotBlank(message = "手机号不能为空")
        @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
        private String phone;

        @NotBlank(message = "验证码不能为空")
        private String code;
    }

    @Data
    public static class SmsChangeForm {
        @NotBlank(message = "验证码不能为空")
        private String code;

        @NotBlank(message = "新密码不能为空")
        @Size(min = 6, max = 20, message = "密码长度需为 6-20 个字符")
        private String newPassword;
    }

    @Data
    public static class RegisterForm {
        @NotBlank(message = "用户名不能为空")
        @Size(min = 4, max = 20, message = "用户名长度需为 4-20 个字符")
        @Pattern(regexp = "^[a-zA-Z0-9_\\u4e00-\\u9fa5]+$", message = "用户名只能包含字母、数字、下划线或中文")
        private String username;

        @NotBlank(message = "密码不能为空")
        @Size(min = 6, max = 20, message = "密码长度需为 6-20 个字符")
        private String password;

        private String nickname;

        @Pattern(regexp = "^$|^1[3-9]\\d{9}$", message = "手机号格式不正确")
        private String phone;

        /** 注册身份：USER-消费者 MERCHANT-商家入驻（默认 USER） */
        private String role;

        /** 商家入驻时填写的店铺名称（role=MERCHANT 时建议填写） */
        private String shopName;

        /** 邀请码（选填，消费者邀请新用户时填写，双方各得积分） */
        @Size(max = 16, message = "邀请码过长")
        private String inviteCode;
    }

    @Data
    public static class LoginForm {
        @NotBlank(message = "用户名不能为空")
        private String username;

        @NotBlank(message = "密码不能为空")
        private String password;

        /** 图形验证码 key（连续失败达到阈值后强制；真实短信模式） */
        private String captchaKey;

        /** 图形验证码内容 */
        private String captchaCode;
    }

    @Data
    public static class EmailSendForm {
        @NotBlank(message = "邮箱不能为空")
        @Pattern(regexp = "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$", message = "邮箱格式不正确")
        @Size(max = 100, message = "邮箱过长")
        private String email;

        @NotBlank(message = "场景不能为空")
        private String scene; // LOGIN / BIND

        /** 图形验证码 key（真实 SMTP 模式的 LOGIN 场景强制） */
        private String captchaKey;

        /** 图形验证码内容 */
        private String captchaCode;
    }

    @Data
    public static class EmailLoginForm {
        @NotBlank(message = "邮箱不能为空")
        @Pattern(regexp = "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$", message = "邮箱格式不正确")
        @Size(max = 100, message = "邮箱过长")
        private String email;

        @NotBlank(message = "验证码不能为空")
        private String code;
    }

    @Data
    public static class EmailBindForm {
        @NotBlank(message = "邮箱不能为空")
        @Pattern(regexp = "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$", message = "邮箱格式不正确")
        @Size(max = 100, message = "邮箱过长")
        private String email;

        @NotBlank(message = "验证码不能为空")
        private String code;
    }
}
