package com.fresh.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fresh.common.BizException;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 微信支付 APIv3 网关（Native 扫码为主，H5 为辅）。
 *
 * <p>只从环境变量/配置读取商户凭证，未配置齐全时 {@link #enabled()} 为 false，
 * 支付链路自动进入 <b>mock 模式</b>：返回可辨识的假二维码与假交易号，绝不发起真实请求。
 * 私钥、APIv3 密钥、平台证书均不写日志。</p>
 *
 * <p>本类刻意不引入第三方 SDK，使用 JDK HttpClient + RSA/AES-GCM 实现：</p>
 * <ul>
 *   <li>请求签名：WECHATPAY2-SHA256-RSA2048（商户私钥）；</li>
 *   <li>回调/响应验签：微信支付平台证书或平台公钥（SHA256withRSA）；</li>
 *   <li>回调报文解密：AES-256-GCM（APIv3 密钥）。</li>
 * </ul>
 */
@Service
public class WechatPayGatewayService {

    private static final Logger log = LoggerFactory.getLogger(WechatPayGatewayService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String AUTH_SCHEMA = "WECHATPAY2-SHA256-RSA2048";
    private static final int MAX_DESCRIPTION = 120;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final SecureRandom random = new SecureRandom();

    @Value("${wechatpay.mch-id:}")
    private String mchId;
    @Value("${wechatpay.app-id:}")
    private String appId;
    @Value("${wechatpay.api-v3-key:}")
    private String apiV3Key;
    @Value("${wechatpay.merchant-serial:}")
    private String merchantSerial;
    @Value("${wechatpay.private-key:}")
    private String privateKeyText;
    @Value("${wechatpay.private-key-path:}")
    private String privateKeyPath;
    @Value("${wechatpay.platform-public-key:}")
    private String platformPublicKeyText;
    @Value("${wechatpay.platform-cert-path:}")
    private String platformCertPath;
    @Value("${wechatpay.notify-url:}")
    private String notifyUrl;
    @Value("${wechatpay.refund-notify-url:}")
    private String refundNotifyUrl;
    @Value("${wechatpay.api-base:https://api.mch.weixin.qq.com}")
    private String apiBase;
    @Value("${wechatpay.h5-app-name:鲜达生鲜}")
    private String h5AppName;
    @Value("${wechatpay.h5-app-url:}")
    private String h5AppUrl;
    @Value("${wechatpay.h5-redirect-url:}")
    private String h5RedirectUrl;
    @Value("${wechatpay.timeout-ms:10000}")
    private long timeoutMs;
    /** 强制 mock（true 时即使凭证齐全也不发真实请求，便于本地联调） */
    @Value("${wechatpay.force-mock:false}")
    private boolean forceMock;

    private volatile PrivateKey merchantPrivateKey;
    private volatile PublicKey wechatPlatformPublicKey;
    private volatile boolean initialized;

    @PostConstruct
    public void init() {
        try {
            if (StringUtils.hasText(resolvePrivateKeyText())) {
                merchantPrivateKey = parsePrivateKey(resolvePrivateKeyText());
            }
            if (StringUtils.hasText(resolvePlatformKeyText())) {
                wechatPlatformPublicKey = parsePlatformPublicKey(resolvePlatformKeyText());
            }
        } catch (Exception e) {
            merchantPrivateKey = null;
            wechatPlatformPublicKey = null;
            log.warn("微信支付密钥解析失败，将使用 mock 模式: {}", e.getMessage());
        }
        initialized = true;
        if (enabled()) {
            log.info("微信支付已启用（APIv3，Native/H5）: mchId={}, appId={}", mchId, appId);
        } else {
            log.warn("[mock] 微信支付配置不完整，当前为 mock 模式（不发起真实请求）：{}", missingFields());
        }
    }

    /** 凭证齐全且未被强制 mock 时才发起真实请求 */
    public boolean enabled() {
        if (!initialized) {
            return false;
        }
        return !forceMock
                && StringUtils.hasText(mchId)
                && StringUtils.hasText(appId)
                && StringUtils.hasText(apiV3Key)
                && StringUtils.hasText(merchantSerial)
                && StringUtils.hasText(notifyUrl)
                && merchantPrivateKey != null
                && wechatPlatformPublicKey != null;
    }

    public boolean mockMode() {
        return !enabled();
    }

    public String appId() {
        return appId;
    }

    public String mchId() {
        return mchId;
    }

    public String notifyUrl() {
        return notifyUrl;
    }

    public String refundNotifyUrl() {
        return StringUtils.hasText(refundNotifyUrl) ? refundNotifyUrl : notifyUrl;
    }

    /**
     * Native 统一下单：返回微信 code_url，前端渲染为二维码供扫码。
     */
    public String nativePay(String outTradeNo, BigDecimal amount, String description) {
        requireReal();
        ObjectNode body = baseOrderBody(outTradeNo, amount, description);
        HttpResponse<String> resp = request("POST", "/v3/pay/transactions/native", body.toString());
        JsonNode node = json(resp, "微信支付 Native 下单失败");
        String codeUrl = node.path("code_url").asText("");
        if (!StringUtils.hasText(codeUrl)) {
            throw new BizException("微信支付 Native 下单失败：未返回 code_url");
        }
        return codeUrl;
    }

    /**
     * H5 统一下单：返回 h5_url（微信外浏览器打开拉起微信支付）。
     *
     * @param payerIp 付款用户真实 IP，微信要求必填
     */
    public String h5Pay(String outTradeNo, BigDecimal amount, String description, String payerIp) {
        requireReal();
        ObjectNode body = baseOrderBody(outTradeNo, amount, description);
        ObjectNode sceneInfo = body.putObject("scene_info");
        sceneInfo.put("payer_client_ip", StringUtils.hasText(payerIp) ? payerIp : "127.0.0.1");
        ObjectNode h5Info = sceneInfo.putObject("h5_info");
        h5Info.put("type", "Wap");
        if (StringUtils.hasText(h5AppName)) {
            h5Info.put("app_name", h5AppName);
        }
        if (StringUtils.hasText(h5AppUrl)) {
            h5Info.put("app_url", h5AppUrl);
        }
        HttpResponse<String> resp = request("POST", "/v3/pay/transactions/h5", body.toString());
        JsonNode node = json(resp, "微信支付 H5 下单失败");
        String h5Url = node.path("h5_url").asText("");
        if (!StringUtils.hasText(h5Url)) {
            throw new BizException("微信支付 H5 下单失败：未返回 h5_url");
        }
        // 微信要求商户在 h5_url 后追加 redirect_url（支付完成后回跳），不能裸跳转
        if (StringUtils.hasText(h5RedirectUrl)) {
            h5Url = h5Url + (h5Url.contains("?") ? "&" : "?")
                    + "redirect_url=" + urlEncode(h5RedirectUrl);
        }
        return h5Url;
    }

    /**
     * mock 模式统一下单：返回可辨识的假二维码与假交易号，不发任何网络请求。
     */
    public Map<String, Object> mockPrepay(String payNo, BigDecimal amount, boolean h5) {
        String prepayId = "MOCKWXPREPAY" + randomHex(16).toUpperCase();
        String transactionId = "MOCKWX" + randomHex(12).toUpperCase();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("channel", h5 ? "微信支付 H5(模拟)" : "微信支付(模拟)");
        params.put("codeUrl", "mockwechat://" + (h5 ? "h5" : "native") + "/" + payNo
                + "?mock=1&amount=" + money(amount));
        params.put("prepayId", prepayId);
        params.put("mockTransactionId", transactionId);
        params.put("amount", amount);
        params.put("expireSeconds", 600);
        params.put("mock", true);
        log.info("[mock] 微信支付统一下单（未发起真实请求）: payNo={}, amount={}, mode={}",
                payNo, money(amount), h5 ? "H5" : "Native");
        return params;
    }

    /**
     * 按商户订单号查单。
     */
    public QueryResult query(String outTradeNo) {
        requireReal();
        String path = "/v3/pay/transactions/out-trade-no/" + urlEncode(outTradeNo)
                + "?mchid=" + urlEncode(mchId);
        try {
            HttpResponse<String> resp = request("GET", path, null);
            if (resp.statusCode() == 404 || resp.statusCode() == 400) {
                JsonNode err = safeJson(resp.body());
                return new QueryResult(false, null, null, null,
                        err.path("code").asText("NOT_FOUND"), err.path("message").asText("订单不存在"));
            }
            JsonNode node = json(resp, "微信支付查单失败");
            String respMch = node.path("mchid").asText("");
            if (StringUtils.hasText(respMch) && !mchId.equals(respMch)) {
                return new QueryResult(false, null, null, null, "MCHID_MISMATCH", "商户号不一致");
            }
            BigDecimal total = cents(node.path("amount").path("total"));
            return new QueryResult(true, node.path("trade_state").asText(""),
                    node.path("transaction_id").asText(""), total, null, null);
        } catch (BizException e) {
            log.warn("微信支付查单失败 outTradeNo={}: {}", outTradeNo, e.getMessage());
            return new QueryResult(false, null, null, null, "QUERY_ERROR", e.getMessage());
        }
    }

    /**
     * 关单：仅未支付订单可关；订单不存在/已关闭按幂等成功处理。
     */
    public boolean close(String outTradeNo) {
        requireReal();
        String path = "/v3/pay/transactions/out-trade-no/" + urlEncode(outTradeNo) + "/close";
        ObjectNode body = MAPPER.createObjectNode();
        body.put("mchid", mchId);
        try {
            HttpResponse<String> resp = request("POST", path, body.toString());
            if (resp.statusCode() == 204) {
                return true;
            }
            JsonNode err = safeJson(resp.body());
            String code = err.path("code").asText("");
            if ("ORDER_NOT_EXIST".equals(code) || "ORDER_CLOSED".equals(code)) {
                return true;
            }
            log.warn("微信支付关单未成功 outTradeNo={} code={} message={}",
                    outTradeNo, code, err.path("message").asText(""));
            return false;
        } catch (BizException e) {
            log.warn("微信支付关单异常 outTradeNo={}: {}", outTradeNo, e.getMessage());
            return false;
        }
    }

    /**
     * 申请退款。outRefundNo 由业务退款单号复用，重复调用微信按幂等处理。
     */
    public RefundResult refund(String outTradeNo, BigDecimal totalAmount, BigDecimal refundAmount,
                               String outRefundNo, String reason) {
        requireReal();
        if (refundAmount == null || refundAmount.signum() <= 0) {
            throw new BizException("退款金额异常");
        }
        if (totalAmount == null || totalAmount.signum() <= 0
                || refundAmount.compareTo(totalAmount) > 0) {
            throw new BizException("退款金额不能超过原支付金额");
        }
        ObjectNode body = MAPPER.createObjectNode();
        body.put("out_trade_no", outTradeNo);
        body.put("out_refund_no", outRefundNo);
        if (StringUtils.hasText(refundNotifyUrl())) {
            body.put("notify_url", refundNotifyUrl());
        }
        if (StringUtils.hasText(reason)) {
            body.put("reason", reason.length() > 80 ? reason.substring(0, 80) : reason);
        }
        ObjectNode amount = body.putObject("amount");
        amount.put("refund", toCents(refundAmount));
        amount.put("total", toCents(totalAmount));
        amount.put("currency", "CNY");
        try {
            HttpResponse<String> resp = request("POST", "/v3/refund/domestic/refunds", body.toString());
            JsonNode node = json(resp, "微信支付退款失败");
            String status = node.path("status").asText("");
            return new RefundResult(!"ABNORMAL".equals(status) && !"CLOSED".equals(status),
                    status, node.path("refund_id").asText(""), null, null);
        } catch (BizException e) {
            log.warn("微信支付退款调用失败 outTradeNo={} outRefundNo={}: {}",
                    outTradeNo, outRefundNo, e.getMessage());
            return new RefundResult(false, null, null, "REFUND_ERROR", e.getMessage());
        }
    }

    /**
     * 退款查询：status=SUCCESS 才算确认出金。
     */
    public RefundQueryResult refundQuery(String outRefundNo) {
        requireReal();
        try {
            HttpResponse<String> resp = request("GET",
                    "/v3/refund/domestic/refunds/" + urlEncode(outRefundNo), null);
            JsonNode node = json(resp, "微信支付退款查询失败");
            return new RefundQueryResult(true, node.path("status").asText(""),
                    node.path("refund_id").asText(""),
                    cents(node.path("amount").path("refund")), null, null);
        } catch (BizException e) {
            log.warn("微信支付退款查询失败 outRefundNo={}: {}", outRefundNo, e.getMessage());
            return new RefundQueryResult(false, null, null, null, "REFUND_QUERY_ERROR", e.getMessage());
        }
    }

    /**
     * 回调验签 + 解密，返回解密后的 resource 业务报文。
     *
     * <p>验签或解密失败一律抛出 {@link NotifyVerifyException}，调用方必须 fail-closed
     * （返回 4xx/5xx 让微信重试），不得把未验签报文当作支付结果。</p>
     *
     * @param expectedEventType 期望的事件类型（如 TRANSACTION.SUCCESS / REFUND.SUCCESS）
     */
    public NotifyMessage parseNotification(String serial, String nonce, String timestamp,
                                           String signature, String body, String expectedEventType) {
        if (!enabled()) {
            throw new NotifyVerifyException("微信支付未配置，拒绝处理回调");
        }
        if (!StringUtils.hasText(nonce) || !StringUtils.hasText(timestamp)
                || !StringUtils.hasText(signature) || !StringUtils.hasText(body)) {
            throw new NotifyVerifyException("微信支付回调缺少签名头或报文");
        }
        verifySignature(timestamp, nonce, body, signature);
        JsonNode root = safeJson(body);
        String eventType = root.path("event_type").asText("");
        if (StringUtils.hasText(expectedEventType) && !expectedEventType.equals(eventType)) {
            throw new NotifyVerifyException("回调事件类型不匹配: " + eventType);
        }
        JsonNode resource = root.path("resource");
        String ciphertext = resource.path("ciphertext").asText("");
        String resNonce = resource.path("nonce").asText("");
        String associatedData = resource.path("associated_data").asText("");
        if (!StringUtils.hasText(ciphertext) || !StringUtils.hasText(resNonce)) {
            throw new NotifyVerifyException("回调资源缺少密文或随机串");
        }
        String plain = decrypt(ciphertext, resNonce, associatedData);
        JsonNode biz = safeJson(plain);
        String notifyId = root.path("id").asText("");
        if (!StringUtils.hasText(notifyId)) {
            notifyId = "WX" + Math.abs((eventType + ":" + plain).hashCode());
        }
        return new NotifyMessage(notifyId, eventType, biz);
    }

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    private ObjectNode baseOrderBody(String outTradeNo, BigDecimal amount, String description) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("appid", appId);
        body.put("mchid", mchId);
        body.put("description", truncate(description, MAX_DESCRIPTION));
        body.put("out_trade_no", outTradeNo);
        body.put("notify_url", notifyUrl);
        ObjectNode amt = body.putObject("amount");
        amt.put("total", toCents(amount));
        amt.put("currency", "CNY");
        return body;
    }

    private HttpResponse<String> request(String method, String pathWithQuery, String body) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(apiBase + pathWithQuery))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("Authorization", authorization(method, pathWithQuery, body == null ? "" : body))
                    .header("User-Agent", "fresh-ecommerce-wechatpay/1.0");
            if ("GET".equals(method)) {
                builder.GET();
            } else {
                builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body,
                        StandardCharsets.UTF_8));
            }
            HttpResponse<String> resp = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            verifyResponseSignature(resp);
            return resp;
        } catch (BizException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("微信支付请求被中断");
        } catch (Exception e) {
            throw new BizException("微信支付请求失败：" + e.getMessage());
        }
    }

    private String authorization(String method, String pathWithQuery, String body) {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = randomHex(16);
        String message = method + "\n" + pathWithQuery + "\n" + timestamp + "\n" + nonce + "\n" + body + "\n";
        String signature = rsaSign(message);
        return AUTH_SCHEMA
                + " mchid=\"" + mchId + "\""
                + ",nonce_str=\"" + nonce + "\""
                + ",signature=\"" + signature + "\""
                + ",timestamp=\"" + timestamp + "\""
                + ",serial_no=\"" + merchantSerial + "\"";
    }

    private String rsaSign(String message) {
        try {
            Signature sign = Signature.getInstance("SHA256withRSA");
            sign.initSign(merchantPrivateKey);
            sign.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(sign.sign());
        } catch (Exception e) {
            throw new BizException("微信支付请求签名失败");
        }
    }

    /** 响应验签：微信对非 204 响应都会带签名头；验签失败视为不可信响应 */
    private void verifyResponseSignature(HttpResponse<String> resp) {
        String signature = resp.headers().firstValue("Wechatpay-Signature").orElse("");
        String nonce = resp.headers().firstValue("Wechatpay-Nonce").orElse("");
        String timestamp = resp.headers().firstValue("Wechatpay-Timestamp").orElse("");
        if (!StringUtils.hasText(signature) || !StringUtils.hasText(nonce)
                || !StringUtils.hasText(timestamp)) {
            if (resp.statusCode() != 204) {
                log.warn("微信支付响应缺少签名头（HTTP {}），按不可信响应处理", resp.statusCode());
            }
            return;
        }
        verifySignature(timestamp, nonce, resp.body() == null ? "" : resp.body(), signature);
    }

    private void verifySignature(String timestamp, String nonce, String body, String signature) {
        try {
            String message = timestamp + "\n" + nonce + "\n" + body + "\n";
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(wechatPlatformPublicKey);
            verifier.update(message.getBytes(StandardCharsets.UTF_8));
            if (!verifier.verify(Base64.getDecoder().decode(signature))) {
                throw new NotifyVerifyException("微信支付签名校验失败");
            }
        } catch (NotifyVerifyException e) {
            throw e;
        } catch (Exception e) {
            throw new NotifyVerifyException("微信支付签名校验异常: " + e.getMessage());
        }
    }

    private String decrypt(String ciphertext, String nonce, String associatedData) {
        try {
            byte[] key = apiV3Key.getBytes(StandardCharsets.UTF_8);
            if (key.length != 32) {
                throw new NotifyVerifyException("APIv3 密钥长度必须为 32 字节");
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
            if (StringUtils.hasText(associatedData)) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            byte[] plain = cipher.doFinal(Base64.getDecoder().decode(ciphertext));
            return new String(plain, StandardCharsets.UTF_8);
        } catch (NotifyVerifyException e) {
            throw e;
        } catch (Exception e) {
            throw new NotifyVerifyException("微信支付回调解密失败: " + e.getMessage());
        }
    }

    private JsonNode json(HttpResponse<String> resp, String failPrefix) {
        JsonNode node = safeJson(resp.body());
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            return node;
        }
        String code = node.path("code").asText("HTTP_" + resp.statusCode());
        String message = node.path("message").asText("");
        throw new BizException(failPrefix + "：" + code + (message.isEmpty() ? "" : " - " + message));
    }

    private static JsonNode safeJson(String body) {
        if (!StringUtils.hasText(body)) {
            return MAPPER.createObjectNode();
        }
        try {
            return MAPPER.readTree(body);
        } catch (Exception e) {
            return MAPPER.createObjectNode();
        }
    }

    private void requireReal() {
        if (!enabled()) {
            throw new BizException("微信支付尚未配置（缺少商户号/APIv3密钥/商户私钥/平台证书/回调地址）");
        }
    }

    private String resolvePrivateKeyText() {
        if (StringUtils.hasText(privateKeyText)) {
            return unescape(privateKeyText);
        }
        return readFile(privateKeyPath);
    }

    private String resolvePlatformKeyText() {
        if (StringUtils.hasText(platformPublicKeyText)) {
            return unescape(platformPublicKeyText);
        }
        return readFile(platformCertPath);
    }

    private static String readFile(String path) {
        if (!StringUtils.hasText(path)) {
            return "";
        }
        try {
            return Files.readString(Path.of(path.trim()), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            log.warn("微信支付密钥文件读取失败 path={}: {}", path, e.getMessage());
            return "";
        }
    }

    private static String unescape(String pem) {
        return pem.replace("\\n", "\n").trim();
    }

    private static PrivateKey parsePrivateKey(String pem) throws Exception {
        if (pem.contains("BEGIN RSA PRIVATE KEY")) {
            throw new IllegalStateException("仅支持 PKCS8 商户私钥（-----BEGIN PRIVATE KEY-----）");
        }
        byte[] der = Base64.getDecoder().decode(stripPem(pem));
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    private static PublicKey parsePlatformPublicKey(String pem) throws Exception {
        if (pem.contains("BEGIN CERTIFICATE")) {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            X509Certificate cert = (X509Certificate) factory.generateCertificate(
                    new ByteArrayInputStream(pem.getBytes(StandardCharsets.UTF_8)));
            return cert.getPublicKey();
        }
        byte[] der = Base64.getDecoder().decode(stripPem(pem));
        return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
    }

    private static String stripPem(String pem) {
        return pem.replaceAll("-----BEGIN [A-Z ]+-----", "")
                .replaceAll("-----END [A-Z ]+-----", "")
                .replaceAll("\\s", "");
    }

    private String missingFields() {
        StringBuilder sb = new StringBuilder();
        appendMissing(sb, "WECHATPAY_MCH_ID", mchId);
        appendMissing(sb, "WECHATPAY_APP_ID", appId);
        appendMissing(sb, "WECHATPAY_API_V3_KEY", apiV3Key);
        appendMissing(sb, "WECHATPAY_MERCHANT_SERIAL", merchantSerial);
        appendMissing(sb, "WECHATPAY_PRIVATE_KEY(_PATH)", resolvePrivateKeyText());
        appendMissing(sb, "WECHATPAY_PLATFORM_CERT(_PATH)", resolvePlatformKeyText());
        appendMissing(sb, "WECHATPAY_NOTIFY_URL", notifyUrl);
        if (forceMock) {
            sb.append("force-mock ");
        }
        return sb.length() == 0 ? "无" : sb.toString().trim();
    }

    private static void appendMissing(StringBuilder sb, String name, String value) {
        if (!StringUtils.hasText(value)) {
            sb.append(name).append(' ');
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static int toCents(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new BizException("支付金额异常");
        }
        try {
            return amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
        } catch (ArithmeticException e) {
            throw new BizException("支付金额精度异常");
        }
    }

    private static BigDecimal cents(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        return BigDecimal.valueOf(node.asLong()).movePointLeft(2);
    }

    private static String money(BigDecimal amount) {
        return amount == null ? "0.00" : amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private String randomHex(int bytes) {
        byte[] buf = new byte[bytes];
        random.nextBytes(buf);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte b : buf) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /** 查单结果：ok=false 表示查询本身失败，不能据此判定未支付 */
    public record QueryResult(boolean ok, String tradeState, String transactionId, BigDecimal amount,
                              String subCode, String subMsg) {

        public boolean paid() {
            return ok && "SUCCESS".equals(tradeState);
        }
    }

    /** 退款受理结果：status=SUCCESS 表示已退款成功，PROCESSING 需继续查询 */
    public record RefundResult(boolean success, String status, String refundId,
                               String subCode, String subMsg) {
    }

    public record RefundQueryResult(boolean ok, String status, String refundId, BigDecimal refundAmount,
                                    String subCode, String subMsg) {

        public boolean refundSucceeded() {
            return ok && "SUCCESS".equals(status);
        }
    }

    /** 验签/解密后的回调报文 */
    public record NotifyMessage(String notifyId, String eventType, JsonNode resource) {
    }

    /** 回调验签失败：调用方必须返回 4xx/5xx，不得继续业务处理 */
    public static class NotifyVerifyException extends RuntimeException {
        public NotifyVerifyException(String message) {
            super(message);
        }
    }
}
