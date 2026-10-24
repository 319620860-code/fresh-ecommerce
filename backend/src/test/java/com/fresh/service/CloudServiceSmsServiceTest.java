package com.fresh.service;

import com.fresh.common.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * CloudServiceSmsService 单测：脚本化 Poster 替身驱动完整请求序列，无真实网络。
 *
 * <p>覆盖：请求 URL/头/体与 SDK 契约一致、手机号规范化、发码-验码-消耗闭环、
 * 一次性语义、上游 4xx（码错）与 5xx/网络故障的区分、notify 能力边界、配置缺失。</p>
 */
class CloudServiceSmsServiceTest {

    private static final String ENDPOINT = "https://fresh-ecommerce.app.workbuddy.host";
    private static final String PUBKEY = "wbpk_test_key";

    private CloudServiceSmsService service;
    private RecordingPoster poster;

    /** 记录请求 + 按脚本返回响应/抛异常。 */
    private static class RecordingPoster implements CloudServiceSmsService.Poster {
        final List<String> urls = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<Map<String, String>> headers = new ArrayList<>();
        final List<Object> script = new ArrayList<>();

        void ok(String body) {
            script.add(body);
        }

        void fail(IOException e) {
            script.add(e);
        }

        @Override
        public String post(String url, String jsonBody, Map<String, String> headers) throws IOException {
            this.urls.add(url);
            this.bodies.add(jsonBody);
            this.headers.add(headers);
            if (script.isEmpty()) {
                throw new IOException("脚本已用完（多余调用）");
            }
            Object next = script.remove(0);
            if (next instanceof IOException) {
                throw (IOException) next;
            }
            return (String) next;
        }
    }

    @BeforeEach
    void setUp() {
        service = new CloudServiceSmsService();
        poster = new RecordingPoster();
        service.setPoster(poster);
        ReflectionTestUtils.setField(service, "endpoint", ENDPOINT);
        ReflectionTestUtils.setField(service, "publishableKey", PUBKEY);
    }

    @Test
    void send_postsContractConformingRequest_andStoresVerificationId() {
        poster.ok("{\"verification_id\":\"vid-1\",\"expires_in\":300}");

        String code = service.send("13800000001", "LOGIN");

        assertNull(code, "真实通道不下发验证码明文");
        assertEquals(1, poster.urls.size());
        assertEquals(ENDPOINT + "/.cloud/auth/v1/verification", poster.urls.get(0));
        assertEquals("{\"phone_number\":\"+86 13800000001\",\"target\":\"ANY\"}", poster.bodies.get(0));
        assertEquals(PUBKEY, poster.headers.get(0).get("x-wb-webapp-access-key"));
    }

    @Test
    void send_normalizesPhoneVariants() {
        poster.ok("{\"verification_id\":\"v\"}");
        service.send("8613800000001", "BIND");
        poster.ok("{\"verification_id\":\"v\"}");
        service.send("008613800000001", "BIND");
        poster.ok("{\"verification_id\":\"v\"}");
        service.send("+86 13800000001", "BIND");
        poster.ok("{\"verification_id\":\"v\"}");
        service.send("138-0000-0001", "BIND");

        assertEquals("{\"phone_number\":\"+86 13800000001\",\"target\":\"ANY\"}", poster.bodies.get(0));
        assertEquals("{\"phone_number\":\"+86 13800000001\",\"target\":\"ANY\"}", poster.bodies.get(1));
        assertEquals("{\"phone_number\":\"+86 13800000001\",\"target\":\"ANY\"}", poster.bodies.get(2));
        assertEquals("{\"phone_number\":\"+86 13800000001\",\"target\":\"ANY\"}", poster.bodies.get(3));
    }

    @Test
    void check_verifiesUpstreamThenServesFromCache() throws Exception {
        poster.ok("{\"verification_id\":\"vid-1\",\"expires_in\":300}");
        service.send("13800000001", "LOGIN");
        poster.ok("{\"verification_token\":\"tok-1\"}");

        assertTrue(service.check("13800000001", "LOGIN", "123456"));
        assertEquals(ENDPOINT + "/.cloud/auth/v1/verification/verify", poster.urls.get(1));
        assertEquals("{\"verification_id\":\"vid-1\",\"verification_code\":\"123456\"}", poster.bodies.get(1));

        // 第二次 check 命中本地缓存，不再打上游（上游验码一次性，不能重复消耗）
        assertTrue(service.check("13800000001", "LOGIN", "123456"));
        assertEquals(2, poster.urls.size(), "缓存命中不应产生新的 HTTP 调用");
    }

    @Test
    void check_withoutPendingVerification_returnsFalse() {
        assertFalse(service.check("13800000001", "LOGIN", "123456"));
        assertTrue(poster.urls.isEmpty(), "未发码不应调用上游");
    }

    @Test
    void check_upstream4xx_meansWrongCode_notFailure() throws Exception {
        poster.ok("{\"verification_id\":\"vid-1\"}");
        service.send("13800000001", "LOGIN");
        poster.fail(new IOException("HTTP 400 body={\"error_code\":\"invalid_code\"}"));

        assertFalse(service.check("13800000001", "LOGIN", "000000"));
    }

    @Test
    void check_upstream5xx_throwsInsteadOfPretendingWrongCode() throws Exception {
        poster.ok("{\"verification_id\":\"vid-1\"}");
        service.send("13800000001", "LOGIN");
        poster.fail(new IOException("HTTP 503 body=upstream busy"));

        BizException e = assertThrows(BizException.class,
                () -> service.check("13800000001", "LOGIN", "123456"));
        assertTrue(e.getMessage().contains("暂不可用"), "瞬时故障应明确报错而非伪装成验证码错误");
    }

    @Test
    void consume_isOneShotViaCache() throws Exception {
        poster.ok("{\"verification_id\":\"vid-1\"}");
        service.send("13800000001", "LOGIN");
        poster.ok("{\"verification_token\":\"tok-1\"}");
        assertTrue(service.check("13800000001", "LOGIN", "123456"));

        assertTrue(service.consume("13800000001", "LOGIN", "123456"), "首次消耗应成功");
        // 第二次：consume 已取走缓存并清除 pending → 直接 false（一次性语义）
        assertFalse(service.consume("13800000001", "LOGIN", "123456"), "一次性码不可二次消耗");
        assertEquals(2, poster.urls.size(), "二次消耗不应再调用上游");
    }

    @Test
    void consume_fallsBackToUpstreamWhenCacheMisses() throws Exception {
        poster.ok("{\"verification_id\":\"vid-1\"}");
        service.send("13800000001", "LOGIN");
        poster.ok("{\"verification_token\":\"tok-1\"}");

        assertTrue(service.consume("13800000001", "LOGIN", "123456"));
        assertEquals(ENDPOINT + "/.cloud/auth/v1/verification/verify", poster.urls.get(1));
    }

    @Test
    void consume_viaFallback_isAlsoOneShot() throws Exception {
        // 直接 consume（BIND/RESET 确认的路径，未经 check）：成功后同一码不可再消费
        poster.ok("{\"verification_id\":\"vid-1\"}");
        service.send("13800000001", "BIND");
        poster.ok("{\"verification_token\":\"tok-1\"}");

        assertTrue(service.consume("13800000001", "BIND", "123456"));
        // 缓存与 pending 已清除 → 第二次直接 false，不打上游
        assertFalse(service.consume("13800000001", "BIND", "123456"), "回落路径同样必须一次性");
        assertEquals(2, poster.urls.size(), "二次消耗不应再调用上游");
    }

    @Test
    void notify_rejectedWithClearCapabilityBoundary() {
        BizException e = assertThrows(BizException.class,
                () -> service.notify("13800000001", "订单履约超时提醒"));
        assertTrue(e.getMessage().contains("cloud-service 仅支持验证码短信"));
        assertTrue(e.getMessage().contains("站内信/邮件"));
        assertTrue(poster.urls.isEmpty(), "notify 不应发出任何 HTTP 请求");
    }

    @Test
    void send_failure_throwsAndStoresNothing() {
        poster.fail(new IOException("HTTP 500 body=boom"));

        assertThrows(BizException.class, () -> service.send("13800000001", "LOGIN"));
        assertFalse(service.check("13800000001", "LOGIN", "123456"),
                "发码失败后不应残留待校验的 verificationId");
    }

    @Test
    void missingConfig_rejected() {
        ReflectionTestUtils.setField(service, "publishableKey", "");
        BizException e = assertThrows(BizException.class, () -> service.send("13800000001", "LOGIN"));
        assertTrue(e.getMessage().contains("sms.cloud.endpoint"));
    }

    @Test
    void extractJsonString_handlesEscapesAndMissingFields() {
        assertEquals("a\"b\\c", CloudServiceSmsService.extractJsonString(
                "{\"verification_id\":\"a\\\"b\\\\c\",\"x\":1}", "verification_id"));
        assertNull(CloudServiceSmsService.extractJsonString("{\"a\":1}", "verification_id"));
        assertNull(CloudServiceSmsService.extractJsonString(null, "verification_id"));
        assertEquals("", CloudServiceSmsService.extractJsonString("{\"verification_id\":\"\"}", "verification_id"));
    }

    @Test
    void normalizePhone_passesThroughNonMobile() {
        assertEquals("abc", CloudServiceSmsService.normalizePhone("abc"));
        assertEquals("", CloudServiceSmsService.normalizePhone(null));
        assertEquals("+86 13800000001", CloudServiceSmsService.normalizePhone("13800000001"));
    }

    @Test
    void scene_isolation_pendingKeyedByScene() throws Exception {
        poster.ok("{\"verification_id\":\"vid-login\"}");
        service.send("13800000001", "LOGIN");
        poster.ok("{\"verification_id\":\"vid-reset\"}");
        service.send("13800000001", "RESET");

        poster.ok("{\"verification_token\":\"tok\"}");
        assertTrue(service.check("13800000001", "RESET", "123456"));
        assertEquals("{\"verification_id\":\"vid-reset\",\"verification_code\":\"123456\"}",
                poster.bodies.get(2), "验码必须用同 scene 发码得到的 verificationId");
    }
}
