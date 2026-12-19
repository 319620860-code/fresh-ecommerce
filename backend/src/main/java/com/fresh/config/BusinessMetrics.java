package com.fresh.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 业务指标出口：把「支付发起 → 支付确认 → 支付通知」这条资金主链路的关键事件
 * 暴露成 Micrometer 指标，由 Prometheus 从 {@code /actuator/prometheus} 抓取。
 *
 * <p>为什么不直接看 HTTP 指标：{@code http_server_requests_seconds} 只能回答
 * 「接口被调了多少次、多快」，回答不了「支付宝渠道这一小时成了几单、成交额多少、
 * 失败是验签被刷还是金额不一致」。这一层补的就是渠道维度和金额维度。</p>
 *
 * <p>指标命名（Micrometer 点号命名，Prometheus 侧自动转为下划线并补 {@code _total}）：</p>
 * <table border="1">
 *   <caption>指标一览</caption>
 *   <tr><th>指标</th><th>类型</th><th>标签</th><th>含义</th></tr>
 *   <tr><td>fresh_payment_initiated_total</td><td>Counter</td><td>channel</td><td>用户发起支付次数</td></tr>
 *   <tr><td>fresh_payment_confirmed_total</td><td>Counter</td><td>channel</td><td>支付确认成功单数</td></tr>
 *   <tr><td>fresh_payment_amount_sum</td><td>Summary</td><td>channel</td><td>成交金额累计（GMV）</td></tr>
 *   <tr><td>fresh_payment_notify_total</td><td>Counter</td><td>channel/result/reason</td><td>异步通知处理结果</td></tr>
 * </table>
 *
 * <p>性能：所有方法只做一次「标签拼 key + 查缓存 + 自增」，无 IO、无锁竞争、
 * 不查数据库，可安全放在事务方法内调用（纳秒级，不会拉长事务）。
 * 标签取值均为有限枚举（渠道名 / 固定原因码），不存在高基数爆指标的风险。</p>
 */
@Component
public class BusinessMetrics {

    /** 渠道/原因缺失时的占位标签：Prometheus 里空标签值难以筛选，统一成 UNKNOWN */
    private static final String UNKNOWN = "UNKNOWN";

    private final MeterRegistry registry;

    /** 已注册的 Meter 缓存：key = 指标名 + 全部标签值，避免热路径反复走 Builder */
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final Map<String, DistributionSummary> summaries = new ConcurrentHashMap<>();

    /** 渠道枚举：与 PaymentServiceImpl 的 want 取值保持同步 */
    private static final String[] CHANNELS = {"ALIPAY", "WECHAT", "WECHAT_H5", "UNIONPAY"};
    /** 通知原因码枚举：与 AlipayPaymentController 的 fail(reason) 调用点保持同步 */
    private static final String[] NOTIFY_FAIL_REASONS = {
            "SIGN_INVALID", "APP_ID_MISMATCH", "PAYMENT_NOT_FOUND", "ORDER_NOT_FOUND",
            "AMOUNT_MISMATCH", "SELLER_MISMATCH", "NOTIFY_ID_MISSING", "EXCEPTION"};

    public BusinessMetrics(MeterRegistry registry) {
        this.registry = registry;
        // 启动即把已知渠道/原因码的序列注册出来（值为 0）：
        // Micrometer 的计数器是「首次自增才注册」，不预热的话 Prometheus 要等到第一笔支付
        // 才看得见这些序列，看板会出现一段「No data」——既不美观，也不便于做「无数据」告警。
        for (String channel : CHANNELS) {
            counter("fresh.payment.initiated", "发起支付的订单数（按渠道）", "channel", channel);
            counter("fresh.payment.confirmed", "支付确认成功的订单数（按渠道）", "channel", channel);
            summary("fresh.payment.amount", "支付金额分布（_sum 即累计成交额 GMV）", "channel", channel);
        }
        counter("fresh.payment.notify", "支付异步通知处理结果",
                "channel", "ALIPAY", "result", "success", "reason", "OK");
        counter("fresh.payment.notify", "支付异步通知处理结果",
                "channel", "ALIPAY", "result", "success", "reason", "DUPLICATE");
        for (String reason : NOTIFY_FAIL_REASONS) {
            counter("fresh.payment.notify", "支付异步通知处理结果",
                    "channel", "ALIPAY", "result", "fail", "reason", reason);
        }
    }

    /**
     * 用户发起支付（点击「立即支付」并成功创建支付单）。
     *
     * @param channel ALIPAY / WECHAT / WECHAT_H5
     */
    public void paymentInitiated(String channel) {
        counter("fresh.payment.initiated", "发起支付的订单数（按渠道）",
                "channel", normalize(channel)).increment();
    }

    /**
     * 支付确认成功：渠道确已扣款，且本地订单/支付单已完成状态流转。
     *
     * @param channel 支付渠道
     * @param amount  实付金额（元）；为空或非正数时只记单数、不记金额
     */
    public void paymentConfirmed(String channel, BigDecimal amount) {
        String tag = normalize(channel);
        counter("fresh.payment.confirmed", "支付确认成功的订单数（按渠道）", "channel", tag).increment();
        if (amount != null && amount.signum() > 0) {
            summary("fresh.payment.amount", "支付金额分布（_sum 即累计成交额 GMV）",
                    "channel", tag).record(amount.doubleValue());
        }
    }

    /**
     * 支付异步通知的处理结果。
     *
     * @param channel 支付渠道
     * @param success 是否处理成功
     * @param reason  固定原因码（{@code OK} / {@code SIGN_INVALID} / {@code AMOUNT_MISMATCH} 等），
     *                必须是有限枚举——不要传异常 message，否则标签基数会随参数变化而膨胀
     */
    public void paymentNotify(String channel, boolean success, String reason) {
        counter("fresh.payment.notify", "支付异步通知处理结果",
                "channel", normalize(channel),
                "result", success ? "success" : "fail",
                "reason", normalize(reason)).increment();
    }

    /** 取（或首次注册）一个带标签的计数器 */
    private Counter counter(String name, String description, String... tags) {
        return counters.computeIfAbsent(cacheKey(name, tags), key -> {
            Counter.Builder builder = Counter.builder(name).description(description);
            for (int i = 0; i + 1 < tags.length; i += 2) {
                builder.tag(tags[i], tags[i + 1]);
            }
            return builder.register(registry);
        });
    }

    /** 取（或首次注册）一个带标签的金额分布摘要 */
    private DistributionSummary summary(String name, String description, String... tags) {
        return summaries.computeIfAbsent(cacheKey(name, tags), key -> {
            // 不设 baseUnit：Micrometer 的 Prometheus 命名约定会把单位拼进指标名
            // （baseUnit=CNY 会导出成 fresh_payment_amount_CNY_sum），
            // 单位交给 Grafana 面板的 Unit 配置表达更直观
            DistributionSummary.Builder builder = DistributionSummary.builder(name).description(description);
            for (int i = 0; i + 1 < tags.length; i += 2) {
                builder.tag(tags[i], tags[i + 1]);
            }
            return builder.register(registry);
        });
    }

    private static String cacheKey(String name, String[] tags) {
        StringBuilder key = new StringBuilder(name);
        for (String tag : tags) {
            key.append('|').append(tag);
        }
        return key.toString();
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? UNKNOWN : value.trim();
    }
}
