package com.fresh.service;

import com.fresh.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 短信验证码 —— 真实腾讯云短信通道。
 *
 * <p>配置 {@code sms.provider=tencent} 且提供腾讯云短信凭证后生效；验证码仅通过短信下发，
 * 接口不返回明文。凭证项见 application.yml 的 {@code sms.tencent.*}。</p>
 *
 * <p>鉴权采用腾讯云 TC3-HMAC-SHA256 签名，直接 HTTP 调用 SendSms 接口，不引入 SDK 依赖。</p>
 */
@Service
@ConditionalOnProperty(name = "sms.provider", havingValue = "tencent")
public class TencentSmsService implements SmsService {

    private static final Logger log = LoggerFactory.getLogger(TencentSmsService.class);

    @Autowired
    private SmsCodeStore store;

    @Value("${sms.tencent.secret-id:}")
    private String secretId;
    @Value("${sms.tencent.secret-key:}")
    private String secretKey;
    @Value("${sms.tencent.sdk-app-id:}")
    private String sdkAppId;
    @Value("${sms.tencent.sign-name:}")
    private String signName;
    @Value("${sms.tencent.template-id:}")
    private String templateId;
    /** 通知类短信模板（告警等非验证码场景）；为空时回落 templateId */
    @Value("${sms.tencent.notify-template-id:}")
    private String notifyTemplateId;
    @Value("${sms.tencent.region:ap-guangzhou}")
    private String region;

    private static final String HOST = "sms.tencentcloudapi.com";
    private static final String SERVICE = "sms";
    private static final String VERSION = "2021-01-11";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    @Override
    public String send(String phone, String scene) {
        assertConfigured();
        String code = store.newCode(phone, scene);
        // 国内手机号补 +86 前缀
        String fullPhone = phone.startsWith("+") ? phone : "+86" + phone;
        String payload = String.format(
                "{\"PhoneNumberSet\":[\"%s\"],\"SmsSdkAppId\":\"%s\",\"SignName\":\"%s\",\"TemplateId\":\"%s\",\"TemplateParamSet\":[\"%s\"]}",
                fullPhone, sdkAppId, signName, templateId, code);
        try {
            String resp = post(payload);
            String bizCode = bizCode(resp);
            if (!"Ok".equals(bizCode)) {
                // 腾讯云 HTTP 200 也可能带业务错误，必须看 Code 才算成功
                log.warn("[SMS][腾讯云] 下发未成功 phone={} bizCode={}",
                        com.fresh.common.PiiMask.phone(phone), bizCode == null ? "UNKNOWN" : bizCode);
                throw new BizException("短信发送失败，请稍后重试");
            }
            // 日志只留「脱敏手机号 + 场景 + 业务码」，不落上游响应体（含明细/回执）
            log.info("[SMS][腾讯云] 已下发 {} 验证码 phone={} bizCode=Ok",
                    scene, com.fresh.common.PiiMask.phone(phone));
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            // 发送失败需作废已生成的验证码，避免用户拿不存在的码
            log.error("[SMS][腾讯云] 发送失败 phone={}", com.fresh.common.PiiMask.phone(phone), e);
            throw new BizException("短信发送失败，请稍后重试");
        }
        // 真实短信不下发验证码明文
        return null;
    }

    @Override
    public boolean check(String phone, String scene, String code) {
        return store.check(phone, scene, code);
    }

    @Override
    public boolean consume(String phone, String scene, String code) {
        return store.consume(phone, scene, code);
    }

    /**
     * 发送通知类短信（告警提醒）。与验证码共用凭证，但使用独立模板
     * {@code sms.tencent.notify-template-id}（回落 templateId），模板内容建议形如
     * 「您的店铺有新的告警：{1}，请登录鲜达生鲜及时处理」。
     */
    @Override
    public void notify(String phone, String text) {
        assertConfigured();
        String tpl = isBlank(notifyTemplateId) ? templateId : notifyTemplateId;
        // 国内手机号补 +86 前缀
        String fullPhone = phone.startsWith("+") ? phone : "+86" + phone;
        String payload = String.format(
                "{\"PhoneNumberSet\":[\"%s\"],\"SmsSdkAppId\":\"%s\",\"SignName\":\"%s\",\"TemplateId\":\"%s\",\"TemplateParamSet\":[\"%s\"]}",
                fullPhone, sdkAppId, signName, tpl, escapeJson(truncate(text, 180)));
        try {
            String resp = post(payload);
            String bizCode = bizCode(resp);
            if (!"Ok".equals(bizCode)) {
                log.warn("[SMS][腾讯云] 通知短信未成功 phone={} bizCode={}",
                        com.fresh.common.PiiMask.phone(phone), bizCode == null ? "UNKNOWN" : bizCode);
                throw new BizException("短信发送失败，请稍后重试");
            }
            log.info("[SMS][腾讯云] 已下发通知短信 phone={} bizCode=Ok",
                    com.fresh.common.PiiMask.phone(phone));
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("[SMS][腾讯云] 通知短信发送失败 phone={}",
                    com.fresh.common.PiiMask.phone(phone), e);
            throw new BizException("短信发送失败，请稍后重试");
        }
    }

    /** 只从上游响应里取业务码（"Code":"Ok" / "Code":"LimitExceeded.PhoneNumberDailyLimit"），不记录响应体 */
    private static String bizCode(String resp) {
        if (resp == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"Code\"\\s*:\\s*\"([^\"]{1,64})\"")
                .matcher(resp);
        return m.find() ? m.group(1) : null;
    }

    /** JSON 字符串转义（模板参数仅一段纯文本，转义引号与反斜杠即可）。 */
    private static String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ");
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private void assertConfigured() {
        if (isBlank(secretId) || isBlank(secretKey) || isBlank(sdkAppId)
                || isBlank(signName) || isBlank(templateId)) {
            throw new BizException("腾讯云短信未配置凭证（sms.tencent.secret-id/secret-key/sdk-app-id/sign-name/template-id）");
        }
    }

    /** 发送 POST 请求并携带 TC3 签名，返回响应体 */
    private String post(String payload) throws Exception {
        long timestamp = System.currentTimeMillis() / 1000;
        String date = ZonedDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));

        // 1. CanonicalRequest
        String canonicalHeaders = "content-type:application/json; charset=utf-8\nhost:" + HOST + "\n";
        String signedHeaders = "content-type;host";
        String hashedPayload = sha256Hex(payload);
        String canonicalRequest = "POST\n/\n\n" + canonicalHeaders + "\n" + signedHeaders + "\n" + hashedPayload;

        // 2. StringToSign
        String credentialScope = date + "/" + SERVICE + "/tc3_request";
        String stringToSign = "TC3-HMAC-SHA256\n" + timestamp + "\n" + credentialScope + "\n" + sha256Hex(canonicalRequest);

        // 3. Signature
        byte[] secretDate = hmacSha256(("TC3" + secretKey).getBytes(StandardCharsets.UTF_8), date);
        byte[] secretService = hmacSha256(secretDate, SERVICE);
        byte[] secretSigning = hmacSha256(secretService, "tc3_request");
        String signature = toHex(hmacSha256(secretSigning, stringToSign));

        // 4. Authorization
        String authorization = "TC3-HMAC-SHA256 Credential=" + secretId + "/" + credentialScope
                + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;

        HttpRequest req = HttpRequest.newBuilder(URI.create("https://" + HOST + "/"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Host", HOST)
                .header("X-TC-Action", "SendSms")
                .header("X-TC-Version", VERSION)
                .header("X-TC-Timestamp", String.valueOf(timestamp))
                .header("X-TC-Region", region)
                .header("Authorization", authorization)
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) {
            throw new BizException("腾讯云短信接口返回 " + resp.statusCode());
        }
        return resp.body();
    }

    private static byte[] hmacSha256(byte[] key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return toHex(md.digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
