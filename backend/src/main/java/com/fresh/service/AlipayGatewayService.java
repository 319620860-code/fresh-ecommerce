package com.fresh.service;

import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.AlipayConfig;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.domain.AlipayTradeCloseModel;
import com.alipay.api.domain.AlipayTradeFastpayRefundQueryModel;
import com.alipay.api.domain.AlipayTradePagePayModel;
import com.alipay.api.domain.AlipayTradePrecreateModel;
import com.alipay.api.domain.AlipayTradeQueryModel;
import com.alipay.api.domain.AlipayTradeRefundModel;
import com.alipay.api.internal.util.AlipaySignature;
import com.alipay.api.request.AlipayTradeCloseRequest;
import com.alipay.api.request.AlipayTradeFastpayRefundQueryRequest;
import com.alipay.api.request.AlipayTradePagePayRequest;
import com.alipay.api.request.AlipayTradePrecreateRequest;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.request.AlipayTradeRefundRequest;
import com.alipay.api.response.AlipayTradeCloseResponse;
import com.alipay.api.response.AlipayTradeFastpayRefundQueryResponse;
import com.alipay.api.response.AlipayTradePagePayResponse;
import com.alipay.api.response.AlipayTradePrecreateResponse;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.alipay.api.response.AlipayTradeRefundResponse;
import com.fresh.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/**
 * 支付宝开放平台网关（AI 网页应用收款）。
 *
 * <p>只从环境变量读取应用配置；未配置齐全时 {@link #enabled()} 为 false，支付宝通道在
 * 支付方式列表中保持「未开通」，不会出现 Mock 或固定成功旁路。私钥/支付宝公钥不写日志。</p>
 */
@Service
public class AlipayGatewayService {

    private static final Logger log = LoggerFactory.getLogger(AlipayGatewayService.class);
    private static final String CHARSET = "UTF-8";
    private static final String SIGN_TYPE = "RSA2";

    @Value("${alipay.app-id:}")
    private String appId;
    @Value("${alipay.private-key:}")
    private String privateKey;
    @Value("${alipay.alipay-public-key:}")
    private String alipayPublicKey;
    @Value("${alipay.private-key-path:}")
    private String privateKeyPath;
    @Value("${alipay.alipay-public-key-path:}")
    private String alipayPublicKeyPath;
    @Value("${alipay.gateway:https://openapi-sandbox.dl.alipaydev.com/gateway.do}")
    private String gateway;
    @Value("${alipay.notify-url:}")
    private String notifyUrl;
    @Value("${alipay.return-url:}")
    private String returnUrl;
    @Value("${alipay.seller-id:}")
    private String sellerId;
    @Value("${alipay.seller-email:}")
    private String sellerEmail;
    /** 应用公钥证书（appCertPublicKey_*.crt）与支付宝根证书（alipayRootCert.crt）路径。
     *  资金类接口（转账）强制证书模式；两个都配置时 client 初始化为证书模式。 */
    @Value("${alipay.app-cert-path:}")
    private String appCertPath;
    @Value("${alipay.root-cert-path:}")
    private String rootCertPath;
    /** 支付宝公钥证书（alipayCertPublicKey_RSA2.crt）：证书模式下响应验签必需 */
    @Value("${alipay.alipay-public-cert-path:}")
    private String alipayPublicCertPath;
    @Value("${server.port:8081}")
    private int serverPort;

    private volatile AlipayClient client;

    /** 证书模式签名参数缓存：SDK 4.40 的 certificateExecute 未注入 app_cert_sn，
     *  且无证书版 pageExecute，因此统一在这里本地算好并挂到请求上。 */
    private volatile String appCertSn;
    private volatile String rootCertSn;

    private String certSn() {
        if (appCertSn == null) {
            try {
                java.security.cert.X509Certificate cert =
                        com.alipay.api.internal.util.AntCertificationUtil.getCertFromPath(appCertPath.trim());
                appCertSn = com.alipay.api.internal.util.AntCertificationUtil.getCertSN(cert);
                log.info("[alipay] 本地计算 app_cert_sn={}", appCertSn);
            } catch (Exception e) {
                log.warn("[alipay] 计算 app_cert_sn 失败: {}", e.getMessage());
            }
        }
        return appCertSn;
    }

    private String rootCertSn() {
        if (rootCertSn == null) {
            try {
                String content = new String(java.nio.file.Files.readAllBytes(
                        java.nio.file.Paths.get(rootCertPath.trim())), java.nio.charset.StandardCharsets.UTF_8);
                rootCertSn = com.alipay.api.internal.util.AntCertificationUtil.getRootCertSN(content);
            } catch (Exception e) {
                log.warn("[alipay] 计算 alipay_root_cert_sn 失败: {}", e.getMessage());
            }
        }
        return rootCertSn;
    }

    /** 把 app_cert_sn / alipay_root_cert_sn 挂到任意请求上（幂等；证书未就绪时直接跳过）。
     *  用反射调 putOtherTextParam，兼容所有 AlipayRequest 实现（含 pageExecute 的请求）。 */
    private void ensureCertParams(Object request) {
        if (request == null || !certMode()) {
            return;
        }
        try {
            java.lang.reflect.Method put =
                    request.getClass().getMethod("putOtherTextParam", String.class, String.class);
            String appSn = certSn();
            if (StringUtils.hasText(appSn)) {
                put.invoke(request, "app_cert_sn", appSn);
            }
            String rootSn = rootCertSn();
            if (StringUtils.hasText(rootSn)) {
                put.invoke(request, "alipay_root_cert_sn", rootSn);
            }
        } catch (Exception e) {
            log.warn("[alipay] 注入证书签名参数失败: {}", e.getMessage());
        }
    }

    public boolean enabled() {
        return StringUtils.hasText(appId) && StringUtils.hasText(resolvedPrivateKey())
                && StringUtils.hasText(resolvedAlipayPublicKey());
    }

    /** 私钥优先取环境变量；否则从受保护文件读取（文件不随仓库提交）。 */
    private String resolvedPrivateKey() {
        if (StringUtils.hasText(privateKey)) {
            return privateKey.trim();
        }
        return readKeyFile(privateKeyPath);
    }

    private String resolvedAlipayPublicKey() {
        if (StringUtils.hasText(alipayPublicKey)) {
            return alipayPublicKey.trim();
        }
        return readKeyFile(alipayPublicKeyPath);
    }

    private static String readKeyFile(String path) {
        if (!StringUtils.hasText(path)) {
            return "";
        }
        try {
            return java.nio.file.Files.readString(java.nio.file.Path.of(path.trim())).trim();
        } catch (Exception e) {
            log.warn("支付宝密钥文件读取失败 path={}: {}", path, e.getMessage());
            return "";
        }
    }

    public String appId() {
        return appId;
    }

    public String notifyUrl() {
        return notifyUrl;
    }

    /** 本地默认指向当前服务端真实回跳路由；公网部署应显式配置 ALIPAY_RETURN_URL。 */
    public String returnUrl() {
        if (StringUtils.hasText(returnUrl)) {
            return returnUrl;
        }
        return "http://127.0.0.1:" + serverPort + "/api/payments/alipay/return";
    }

    public boolean sellerConfigured() {
        return StringUtils.hasText(sellerId) || StringUtils.hasText(sellerEmail);
    }

    public boolean sellerMatches(String notifySellerId, String notifySellerEmail) {
        if (StringUtils.hasText(sellerId) && sellerId.equals(notifySellerId)) {
            return true;
        }
        return StringUtils.hasText(sellerEmail) && sellerEmail.equals(notifySellerEmail);
    }

    public String pagePay(String outTradeNo, BigDecimal amount, String subject) {
        requireConfigured();
        try {
            AlipayTradePagePayRequest request = new AlipayTradePagePayRequest();
            if (StringUtils.hasText(notifyUrl)) {
                request.setNotifyUrl(notifyUrl);
            }
            request.setReturnUrl(returnUrl());
            AlipayTradePagePayModel model = new AlipayTradePagePayModel();
            model.setOutTradeNo(outTradeNo);
            model.setTotalAmount(money(amount));
            model.setSubject(subject);
            model.setProductCode("FAST_INSTANT_TRADE_PAY");
            request.setBizModel(model);
            ensureCertParams(request);
            AlipayTradePagePayResponse response = client().pageExecute(request, "POST");
            if (!response.isSuccess() || !StringUtils.hasText(response.getBody())) {
                throw new BizException("支付宝下单失败：" + safeMsg(response.getSubCode(), response.getSubMsg()));
            }
            return browserSafeForm(response.getBody());
        } catch (BizException e) {
            throw e;
        } catch (AlipayApiException e) {
            log.warn("支付宝 page.pay 调用异常: {}", e.getMessage());
            throw new BizException("支付宝下单失败，请稍后重试");
        }
    }

    /**
     * 当面付预下单（alipay.trade.precreate）：返回支付宝官方收款二维码短链（https://qr.alipay.com/...），
     * 直接渲染成付款二维码即可被支付宝 App 扫码支付。应用未签约「当面付」时网关会拒绝，
     * 本方法返回空串（不抛异常），由调用方降级 {@link #pagePayUrl}。响应验签 fail-closed。
     */
    public String precreate(String outTradeNo, BigDecimal amount, String subject) {
        requireConfigured();
        try {
            AlipayTradePrecreateRequest request = new AlipayTradePrecreateRequest();
            if (StringUtils.hasText(notifyUrl)) {
                request.setNotifyUrl(notifyUrl);
            }
            AlipayTradePrecreateModel model = new AlipayTradePrecreateModel();
            model.setOutTradeNo(outTradeNo);
            model.setTotalAmount(money(amount));
            model.setSubject(subject);
            request.setBizModel(model);
            ensureCertParams(request);
            AlipayTradePrecreateResponse response = execute(request);
            if (!response.isSuccess() || !StringUtils.hasText(response.getQrCode())) {
                // 日志只记录业务码，不落上游原始报文/明细（可能含买家账号、金额明细等 PII）
                log.info("支付宝当面付预下单未成功 outTradeNo={} subCode={}",
                        outTradeNo, response.getSubCode());
                return "";
            }
            return response.getQrCode();
        } catch (AlipayApiException e) {
            log.warn("支付宝 precreate 调用异常: {}", e.getMessage());
            return "";
        }
    }

    /**
     * 网页支付 GET 网关链接（pageExecute 的 GET 形态）：链接本身携带全部签名参数，
     * 可直接编码为二维码，支付宝 App 扫码后在内置浏览器打开收银台，桌面浏览器同样可用。
     * 与 {@link #pagePay} 同一产品（FAST_INSTANT_TRADE_PAY），入账判定共用 query。
     */
    public String pagePayUrl(String outTradeNo, BigDecimal amount, String subject) {
        requireConfigured();
        try {
            AlipayTradePagePayRequest request = new AlipayTradePagePayRequest();
            if (StringUtils.hasText(notifyUrl)) {
                request.setNotifyUrl(notifyUrl);
            }
            request.setReturnUrl(returnUrl());
            AlipayTradePagePayModel model = new AlipayTradePagePayModel();
            model.setOutTradeNo(outTradeNo);
            model.setTotalAmount(money(amount));
            model.setSubject(subject);
            model.setProductCode("FAST_INSTANT_TRADE_PAY");
            request.setBizModel(model);
            ensureCertParams(request);
            AlipayTradePagePayResponse response = client().pageExecute(request, "GET");
            if (!response.isSuccess() || !StringUtils.hasText(response.getBody())) {
                throw new BizException("支付宝下单失败：" + safeMsg(response.getSubCode(), response.getSubMsg()));
            }
            return response.getBody();
        } catch (BizException e) {
            throw e;
        } catch (AlipayApiException e) {
            log.warn("支付宝 pagePayUrl 调用异常: {}", e.getMessage());
            throw new BizException("支付宝下单失败，请稍后重试");
        }
    }

    /**
     * SDK 生成的 action 用裸 & 拼接查询参数，浏览器会把 &notify_url 解析成 ¬ify_url，
     * 导致 notify_url 丢失、return_url 被污染；交给浏览器前先把 action 内的裸 & 转义。
     */
    static String browserSafeForm(String html) {
        if (html == null) {
            return null;
        }
        int start = html.indexOf("action=\"");
        if (start < 0) {
            return html;
        }
        int valueStart = start + "action=\"".length();
        int end = html.indexOf('"', valueStart);
        if (end < 0) {
            return html;
        }
        String action = html.substring(valueStart, end);
        String escaped = action.replaceAll("&(?!(?:amp|lt|gt|quot|apos|#\\d+|#x[0-9a-fA-F]+);)", "&amp;");
        return html.substring(0, valueStart) + escaped + html.substring(end);
    }

    public QueryResult query(String outTradeNo) {
        requireConfigured();
        try {
            AlipayTradeQueryRequest request = new AlipayTradeQueryRequest();
            AlipayTradeQueryModel model = new AlipayTradeQueryModel();
            model.setOutTradeNo(outTradeNo);
            request.setBizModel(model);
            ensureCertParams(request);
            AlipayTradeQueryResponse response = execute(request);
            if (!response.isSuccess()) {
                return new QueryResult(null, null, null, response.getSubCode(), response.getSubMsg());
            }
            return new QueryResult(response.getTradeStatus(), response.getTradeNo(),
                    decimal(response.getTotalAmount()), null, null);
        } catch (Exception e) {
            log.warn("支付宝交易查询异常 outTradeNo={}: {}", outTradeNo, e.getMessage());
            return new QueryResult(null, null, null, "QUERY_ERROR", e.getMessage());
        }
    }

    public RefundResult refund(String outTradeNo, BigDecimal amount, String outRequestNo, String reason) {
        requireConfigured();
        try {
            AlipayTradeRefundRequest request = new AlipayTradeRefundRequest();
            AlipayTradeRefundModel model = new AlipayTradeRefundModel();
            model.setOutTradeNo(outTradeNo);
            model.setRefundAmount(money(amount));
            model.setOutRequestNo(outRequestNo);
            if (StringUtils.hasText(reason)) {
                model.setRefundReason(reason.length() > 80 ? reason.substring(0, 80) : reason);
            }
            request.setBizModel(model);
            ensureCertParams(request);
            AlipayTradeRefundResponse response = execute(request);
            return new RefundResult(response.isSuccess(), response.getFundChange(),
                    decimal(response.getRefundFee()), response.getTradeNo(),
                    response.getSubCode(), response.getSubMsg());
        } catch (Exception e) {
            log.warn("支付宝退款调用异常 outTradeNo={} outRequestNo={}: {}", outTradeNo, outRequestNo, e.getMessage());
            return new RefundResult(false, null, null, null, "REFUND_ERROR", e.getMessage());
        }
    }

    public RefundQueryResult refundQuery(String outTradeNo, String outRequestNo) {
        requireConfigured();
        try {
            AlipayTradeFastpayRefundQueryRequest request = new AlipayTradeFastpayRefundQueryRequest();
            AlipayTradeFastpayRefundQueryModel model = new AlipayTradeFastpayRefundQueryModel();
            model.setOutTradeNo(outTradeNo);
            model.setOutRequestNo(outRequestNo);
            request.setBizModel(model);
            ensureCertParams(request);
            AlipayTradeFastpayRefundQueryResponse response = execute(request);
            return new RefundQueryResult(response.isSuccess(), response.getRefundStatus(),
                    decimal(response.getRefundAmount()), response.getSubCode(), response.getSubMsg());
        } catch (Exception e) {
            log.warn("支付宝退款查询异常 outTradeNo={} outRequestNo={}: {}", outTradeNo, outRequestNo, e.getMessage());
            return new RefundQueryResult(false, null, null, "REFUND_QUERY_ERROR", e.getMessage());
        }
    }

    public boolean close(String outTradeNo) {
        requireConfigured();
        try {
            AlipayTradeCloseRequest request = new AlipayTradeCloseRequest();
            AlipayTradeCloseModel model = new AlipayTradeCloseModel();
            model.setOutTradeNo(outTradeNo);
            request.setBizModel(model);
            ensureCertParams(request);
            AlipayTradeCloseResponse response = execute(request);
            if (!response.isSuccess()) {
                log.warn("支付宝关单未成功 outTradeNo={} subCode={}", outTradeNo,
                        response.getSubCode());
            }
            return response.isSuccess();
        } catch (Exception e) {
            log.warn("支付宝关单异常 outTradeNo={}: {}", outTradeNo, e.getMessage());
            return false;
        }
    }

    /**
     * 单笔转账到支付宝账户（alipay.fund.trans.uni.transfer）：把平台资金实时转给商家收款账户。
     * 收款账户为 2088 开头纯数字时按 ALIPAY_USER_ID 直传；否则视为支付宝登录账号，
     * 按接口要求用支付宝公钥做 RSA 加密后传 ALIPAY_LOGON_ID。
     * 返回支付宝转账受理状态：SUCCESS-到账 DEALING-受理中（T+0 排队，资金已出平台）；
     * 权限/参数失败返回 fail=false 并带 subCode/subMsg（未签约「转账到支付宝账户」时报 ISV 权限错误）。
     */
    public TransferResult transferToAlipay(String outBizNo, BigDecimal amount, String payeeAccount,
                                           String title, String remark) {
        requireConfigured();
        if (!StringUtils.hasText(payeeAccount)) {
            return new TransferResult(false, null, null, "NO_PAYEE", "收款账户为空");
        }
        try {
            com.alipay.api.domain.AlipayFundTransUniTransferModel model =
                    new com.alipay.api.domain.AlipayFundTransUniTransferModel();
            model.setOutBizNo(outBizNo);
            model.setTransAmount(money(amount));
            model.setProductCode("TRANS_ACCOUNT_NO_PWD");
            model.setBizScene("DIRECT_TRANSFER");
            model.setOrderTitle(StringUtils.hasText(title) ? title : "商家提现打款");
            if (StringUtils.hasText(remark)) {
                model.setRemark(remark.length() > 200 ? remark.substring(0, 200) : remark);
            }
            com.alipay.api.domain.Participant payee = new com.alipay.api.domain.Participant();
            String account = payeeAccount.trim();
            if (account.matches("2088\\d{11,15}")) {
                payee.setIdentity(account);
                payee.setIdentityType("ALIPAY_USER_ID");
            } else {
                payee.setIdentity(AlipaySignature.rsaEncrypt(account, resolvedAlipayPublicKey(), CHARSET));
                payee.setIdentityType("ALIPAY_LOGON_ID");
            }
            model.setPayeeInfo(payee);
            com.alipay.api.request.AlipayFundTransUniTransferRequest request =
                    new com.alipay.api.request.AlipayFundTransUniTransferRequest();
            request.setBizModel(model);
            // 证书模式兜底：显式挂 app_cert_sn / alipay_root_cert_sn（SDK 未注入时网关会报 isv.missing-app-cert-sn）
            ensureCertParams(request);
            com.alipay.api.response.AlipayFundTransUniTransferResponse response = certMode()
                    ? client().certificateExecute(request)
                    : client().execute(request);
            if (!response.isSuccess()) {
                log.warn("支付宝转账未成功 outBizNo={} subCode={}", outBizNo,
                        response.getSubCode());
                return new TransferResult(false, null, null, response.getSubCode(), response.getSubMsg());
            }
            return new TransferResult(true, response.getOrderId(), response.getStatus(), null, null);
        } catch (Exception e) {
            log.warn("支付宝转账调用异常 outBizNo={}: {}", outBizNo, e.getMessage());
            return new TransferResult(false, null, null, "TRANSFER_ERROR", e.getMessage());
        }
    }

    /**
     * 查询单笔转账结果（alipay.fund.trans.order.query）：按渠道单号 order_id 优先，
     * 其次按 out_biz_no。ok=false 表示查询本身失败（网络/验签/权限），调用方不得据此判失败，
     * 应保持受理中并退避重试。
     */
    public TransferQueryResult queryTransfer(String outBizNo, String orderId) {
        requireConfigured();
        try {
            com.alipay.api.domain.AlipayFundTransOrderQueryModel model =
                    new com.alipay.api.domain.AlipayFundTransOrderQueryModel();
            if (StringUtils.hasText(orderId)) {
                model.setOrderId(orderId.trim());
            }
            if (StringUtils.hasText(outBizNo)) {
                model.setOutBizNo(outBizNo.trim());
            }
            com.alipay.api.request.AlipayFundTransOrderQueryRequest request =
                    new com.alipay.api.request.AlipayFundTransOrderQueryRequest();
            request.setBizModel(model);
            ensureCertParams(request);
            com.alipay.api.response.AlipayFundTransOrderQueryResponse response = certMode()
                    ? client().certificateExecute(request)
                    : client().execute(request);
            if (!response.isSuccess()) {
                log.warn("支付宝转账查询未成功 outBizNo={} orderId={} subCode={}",
                        outBizNo, orderId, response.getSubCode());
                return new TransferQueryResult(false, null, null, null,
                        response.getSubCode(), response.getSubMsg());
            }
            return new TransferQueryResult(true, response.getStatus(), response.getOrderId(),
                    response.getFailReason(), null, null);
        } catch (Exception e) {
            log.warn("支付宝转账查询异常 outBizNo={} orderId={}: {}", outBizNo, orderId, e.getMessage());
            return new TransferQueryResult(false, null, null, null, "QUERY_ERROR", e.getMessage());
        }
    }

    /**
     * 验证支付宝异步通知/同步回跳签名。验签前不得删改参数；
     * 参数中的 sign/sign_type 由 SDK 排除。
     */
    public boolean verify(Map<String, String> params) {
        if (!enabled() || params == null || params.isEmpty()) {
            return false;
        }
        try {
            String signType = params.getOrDefault("sign_type", SIGN_TYPE);
            return AlipaySignature.rsaCheckV1(params, resolvedAlipayPublicKey(), CHARSET, signType);
        } catch (Exception e) {
            log.warn("支付宝验签异常: {}", e.getMessage());
            return false;
        }
    }

    private AlipayClient client() {
        AlipayClient local = client;
        if (local == null) {
            synchronized (this) {
                local = client;
                if (local == null) {
                    try {
                        boolean useCert = certMode();
                        log.info("[alipay] 客户端初始化 certMode={} appCertPath={} rootCertPath={}",
                                useCert, appCertPath, rootCertPath);
                        if (useCert) {
                            // 证书模式：资金类接口（转账）强制。SDK 的 AlipayConfig 构造不加载证书，
                            // 必须用 CertAlipayRequest 构造，客户端初始化时才会计算 app_cert_sn / alipay_root_cert_sn
                            com.alipay.api.CertAlipayRequest certReq = new com.alipay.api.CertAlipayRequest();
                            certReq.setServerUrl(gateway);
                            certReq.setAppId(appId);
                            certReq.setPrivateKey(resolvedPrivateKey());
                            certReq.setFormat("json");
                            certReq.setCharset(CHARSET);
                            certReq.setSignType(SIGN_TYPE);
                            certReq.setCertPath(appCertPath.trim());
                            certReq.setRootCertPath(rootCertPath.trim());
                            if (StringUtils.hasText(alipayPublicCertPath)
                                    && new java.io.File(alipayPublicCertPath.trim()).isFile()) {
                                // 证书模式响应验签依赖支付宝公钥证书；缺省会抛 alipayPublicCertMap NPE
                                certReq.setAlipayPublicCertPath(alipayPublicCertPath.trim());
                            }
                            local = new DefaultAlipayClient(certReq);
                        } else {
                            AlipayConfig config = new AlipayConfig();
                            config.setServerUrl(gateway);
                            config.setAppId(appId);
                            config.setPrivateKey(resolvedPrivateKey());
                            config.setFormat("json");
                            config.setAlipayPublicKey(resolvedAlipayPublicKey());
                            config.setCharset(CHARSET);
                            config.setSignType(SIGN_TYPE);
                            local = new DefaultAlipayClient(config);
                        }
                    } catch (AlipayApiException e) {
                        log.warn("支付宝客户端初始化失败: {}", e.getMessage());
                        throw new BizException("支付宝客户端初始化失败，请检查应用配置");
                    }
                    // 诊断：证书模式下 SDK 应已算出 app_cert_sn，为空则资金接口必然报 isv.missing-app-cert-sn
                    try {
                        java.lang.reflect.Field snField =
                                com.alipay.api.AbstractAlipayClient.class.getDeclaredField("appCertSN");
                        snField.setAccessible(true);
                        log.info("[alipay] 客户端就绪 appCertSN={}", snField.get(local));
                    } catch (Exception ignore) {
                        log.info("[alipay] 客户端就绪（appCertSN 反射不可用）");
                    }
                    client = local;
                }
            }
        }
        return local;
    }

    /**
     * 统一执行入口：公钥证书模式必须走 SDK 的 certificateExecute（execute 会直接报
     * "证书模式下请改为调用 certificateExecute"），普通公钥模式仍走 execute。
     * ensureCertParams 已在调用前注入 app_cert_sn / alipay_root_cert_sn。
     */
    private <T extends com.alipay.api.AlipayResponse> T execute(
            com.alipay.api.AlipayRequest<T> request) throws AlipayApiException {
        return certMode() ? client().certificateExecute(request) : client().execute(request);
    }

    /** 公钥证书模式（应用公钥证书 + 支付宝根证书均已配置为存在的文件路径） */
    public boolean certMode() {
        return StringUtils.hasText(appCertPath) && new java.io.File(appCertPath.trim()).isFile()
                && StringUtils.hasText(rootCertPath) && new java.io.File(rootCertPath.trim()).isFile();
    }

    private void requireConfigured() {
        if (!enabled()) {
            throw new BizException("支付宝支付尚未配置（缺少 ALIPAY_APP_ID / 私钥 / 支付宝公钥）");
        }
    }

    private static String money(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new BizException("支付金额异常");
        }
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static BigDecimal decimal(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return new BigDecimal(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String safeMsg(String subCode, String subMsg) {
        String code = StringUtils.hasText(subCode) ? subCode : "unknown";
        String msg = StringUtils.hasText(subMsg) ? subMsg : "未知错误";
        return code + " - " + msg;
    }

    public record QueryResult(String tradeStatus, String tradeNo, BigDecimal totalAmount,
                              String subCode, String subMsg) {
        public boolean paid() {
            return "TRADE_SUCCESS".equals(tradeStatus) || "TRADE_FINISHED".equals(tradeStatus);
        }
    }

    public record RefundResult(boolean success, String fundChange, BigDecimal refundFee, String tradeNo,
                               String subCode, String subMsg) {
    }

    public record RefundQueryResult(boolean success, String refundStatus, BigDecimal refundAmount,
                                    String subCode, String subMsg) {
        public boolean refundSucceeded() {
            return "REFUND_SUCCESS".equals(refundStatus);
        }
    }

    public record TransferResult(boolean success, String orderId, String status,
                                 String subCode, String subMsg) {
    }

    public record TransferQueryResult(boolean ok, String status, String orderId,
                                      String failReason, String subCode, String subMsg) {

        public boolean succeeded() {
            return ok && "SUCCESS".equals(status);
        }

        public boolean failed() {
            return ok && "FAIL".equals(status);
        }

        /** 受理中/结果未知：保持 PROCESSING，等待下次查询 */
        public boolean pending() {
            return ok && !succeeded() && !failed();
        }
    }
}
