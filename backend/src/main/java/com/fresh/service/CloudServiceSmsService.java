package com.fresh.service;

import com.fresh.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 短信验证码 —— cloud-service 云端通道（免腾讯云企业资质）。
 *
 * <p>与另外两个实现的本质差异：{@link MockSmsService} 本地生成验证码、{@link TencentSmsService}
 * 本地生成 + 腾讯云模板送达，而本类是<b>云端生成、云端校验</b>——验证码由 cloud-service
 *  auth 模块的 OTP 能力产生并只经短信下发，{@code check/consume} 通过云端验码完成，
 * 服务端不接触明文验证码。</p>
 *
 * <p>契约来源（{@code @tencent-ai/workbuddy-cloud-sdk} 源码，非猜测）：</p>
 * <ul>
 *   <li>发码：{@code POST {endpoint}/.cloud/auth/v1/verification}，
 *       头 {@code x-wb-webapp-access-key: <publishableKey>}，
 *       体 {@code {"phone_number":"+86 138xxxx","target":"ANY"}} → {@code {"verification_id":"...","expires_in":300}}</li>
 *   <li>验码：{@code POST {endpoint}/.cloud/auth/v1/verification/verify}，
 *       体 {@code {"verification_id":"...","verification_code":"..."}} → {@code {"verification_token":"..."}}</li>
 * </ul>
 *
 * <p>能力边界（如实说明）：cloud-service 只提供 <b>OTP 验证码</b>短信，没有「任意内容通知短信」
 * 接口，因此 {@link #notify} 直接抛错——告警通知请走站内信/邮件通道
 * （{@code alert.channels=inbox,email}），或配置 {@code sms.provider=tencent}。</p>
 *
 * <p>可测试性：HTTP 抽象为 {@link Poster}，单测用脚本化替身驱动完整请求序列，无需真实网络
 * （与 {@code MinimalSmtpClient} 的 Transport 模式一致）。</p>
 */
@Service
@ConditionalOnProperty(name = "sms.provider", havingValue = "cloud")
public class CloudServiceSmsService implements SmsService {

    private static final Logger log = LoggerFactory.getLogger(CloudServiceSmsService.class);

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    /** HTTP 抽象：便于单测替身，也便于未来换客户端。 */
    interface Poster {
        String post(String url, String jsonBody, Map<String, String> headers) throws IOException;
    }

    private static final Poster HTTP_POSTER = (url, jsonBody, headers) -> {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json; charset=utf-8");
            headers.forEach(b::header);
            HttpResponse<String> resp = CLIENT.send(
                    b.POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8)).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                throw new IOException("HTTP " + resp.statusCode() + " body=" + resp.body());
            }
            return resp.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("HTTP 调用被中断", e);
        }
    };

    @Value("${sms.cloud.endpoint:}")
    private String endpoint;

    @Value("${sms.cloud.publishable-key:}")
    private String publishableKey;

    private Poster poster = HTTP_POSTER;

    /** phone|scene -> 云端 verification_id（发码后待校验）。 */
    private final Map<String, String> pending = new ConcurrentHashMap<>();
    /** phone|scene -> 验码成功的过期时刻（上游验码一次性，缓存供给后续 consume 复用）。 */
    private final Map<String, Long> verified = new ConcurrentHashMap<>();

    /** 单测注入替身。 */
    void setPoster(Poster poster) {
        this.poster = poster;
    }

    @Override
    public String send(String phone, String scene) {
        assertConfigured();
        String fullPhone = normalizePhone(phone);
        String body = "{\"phone_number\":\"" + escapeJson(fullPhone) + "\",\"target\":\"ANY\"}";
        try {
            String resp = poster.post(endpoint + "/.cloud/auth/v1/verification", body, authHeaders());
            String vid = extractJsonString(resp, "verification_id");
            if (vid == null || vid.isBlank()) {
                throw new BizException("cloud-service 发码响应缺少 verification_id");
            }
            pending.put(key(phone, scene), vid);
            log.info("[SMS][cloud-service] 已向 {} 下发 {} 验证码（云端生成，有效期 300s）", mask(phone), scene);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("[SMS][cloud-service] 发码失败 phone={}", mask(phone), e);
            throw new BizException("短信发送失败，请稍后重试");
        }
        // 真实通道不下发验证码明文
        return null;
    }

    @Override
    public boolean check(String phone, String scene, String code) {
        if (code == null || code.isBlank()) {
            return false;
        }
        // 已验过（缓存未过期）→ 直接认可，避免上游一次性验码被重复调用耗掉
        if (isVerified(phone, scene)) {
            return true;
        }
        String vid = pending.get(key(phone, scene));
        if (vid == null || vid.isBlank()) {
            return false;
        }
        try {
            if (verify(vid, code)) {
                verified.put(key(phone, scene), System.currentTimeMillis() + 300_000);
                return true;
            }
            return false;
        } catch (IOException e) {
            // 网络/5xx 等瞬时故障：抛出让上层明确失败，而不是伪装成「验证码错误」
            log.error("[SMS][cloud-service] 验码请求失败 phone={}", mask(phone), e);
            throw new BizException("验证码校验服务暂不可用，请稍后重试");
        }
    }

    @Override
    public boolean consume(String phone, String scene, String code) {
        if (isVerified(phone, scene)) {
            // 一次性：取走即失效
            verified.remove(key(phone, scene));
            pending.remove(key(phone, scene));
            return true;
        }
        // 缓存未命中（如 BIND/RESET 确认直接消费，未经 check）：直接走上游验码；
        // 成功后必须同样清除——否则同一码可被第二次 consume 复用（双消耗）
        boolean ok = check(phone, scene, code);
        if (ok) {
            verified.remove(key(phone, scene));
            pending.remove(key(phone, scene));
        }
        return ok;
    }

    /**
     * 通知类短信：cloud-service 不提供（仅 OTP 验证码）。明确抛错而非静默降级——
     * 由 AlertDispatcher 记 FAILED 流水，避免「以为发出去了」的假象。
     */
    @Override
    public void notify(String phone, String text) {
        throw new BizException("cloud-service 仅支持验证码短信（OTP），不支持通知类短信；"
                + "告警请走站内信/邮件通道（alert.channels=inbox,email）或配置 sms.provider=tencent");
    }

    // ------------------------------------------------------------------
    // 内部

    private boolean verify(String verificationId, String code) throws IOException {
        String body = "{\"verification_id\":\"" + escapeJson(verificationId)
                + "\",\"verification_code\":\"" + escapeJson(code) + "\"}";
        try {
            String resp = poster.post(endpoint + "/.cloud/auth/v1/verification/verify", body, authHeaders());
            String token = extractJsonString(resp, "verification_token");
            return token != null && !token.isBlank();
        } catch (IOException e) {
            String msg = String.valueOf(e.getMessage());
            // 上游对错误验证码返回 4xx：属于「码不正确」，非故障
            if (msg.contains("HTTP 4")) {
                log.info("[SMS][cloud-service] 验码未通过（{}）", msg.length() > 120 ? msg.substring(0, 120) : msg);
                return false;
            }
            throw e;
        }
    }

    private Map<String, String> authHeaders() {
        Map<String, String> h = new HashMap<>();
        h.put("x-wb-webapp-access-key", publishableKey);
        return h;
    }

    private boolean isVerified(String phone, String scene) {
        Long exp = verified.get(key(phone, scene));
        return exp != null && exp > System.currentTimeMillis();
    }

    private void assertConfigured() {
        if (isBlank(endpoint) || isBlank(publishableKey)) {
            throw new BizException("cloud-service 短信未配置（sms.cloud.endpoint / sms.cloud.publishable-key）");
        }
    }

    /**
     * 手机号规范化（与 SDK normalizePhone 一致）：去非数字；0086/86 前缀剥离；
     * 11 位国内号补 {@code +86 }（上游要求国际格式带空格）；其余原样返回。
     */
    static String normalizePhone(String phone) {
        if (phone == null) {
            return "";
        }
        String digits = phone.replaceAll("\\D", "");
        String local = digits;
        if (local.startsWith("0086")) {
            local = local.substring(4);
        } else if (local.startsWith("86") && local.length() == 13) {
            local = local.substring(2);
        }
        return local.matches("1\\d{10}") ? "+86 " + local : phone;
    }

    private static String key(String phone, String scene) {
        return phone + "|" + (scene == null ? "" : scene);
    }

    private static String mask(String phone) {
        if (phone == null || phone.length() < 7) {
            return "***";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** 极简 JSON 字符串字段提取（响应结构固定，无需引入解析器依赖）。 */
    static String extractJsonString(String json, String field) {
        if (json == null) {
            return null;
        }
        String pat = "\"" + field + "\"";
        int i = json.indexOf(pat);
        if (i < 0) {
            return null;
        }
        int c = json.indexOf(':', i + pat.length());
        if (c < 0) {
            return null;
        }
        int q1 = json.indexOf('"', c + 1);
        if (q1 < 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int j = q1 + 1; j < json.length(); j++) {
            char ch = json.charAt(j);
            if (ch == '\\' && j + 1 < json.length()) {
                char nx = json.charAt(++j);
                sb.append(nx == 'n' ? '\n' : nx == 't' ? '\t' : nx);
                continue;
            }
            if (ch == '"') {
                return sb.toString();
            }
            sb.append(ch);
        }
        return null;
    }
}
