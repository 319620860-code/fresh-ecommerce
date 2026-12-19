package com.fresh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fresh.common.PaymentEventPublisher;
import com.fresh.config.BusinessMetrics;
import com.fresh.entity.Order;
import com.fresh.entity.Payment;
import com.fresh.entity.PaymentNotifyEvent;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.PaymentNotifyEventMapper;
import com.fresh.service.AlipayGatewayService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

/**
 * 支付宝 AI 网页应用收款：异步通知 + 同步回跳结果页。
 *
 * <p>异步通知是支付成功的可信来源；同步回跳仅作为结束提示，通过服务端交易查询确认，
 * 不直接信任 URL 参数。所有外部通知参数验签前不删改。</p>
 */
@RestController
public class AlipayPaymentController {

    private static final Logger log = LoggerFactory.getLogger(AlipayPaymentController.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    private AlipayGatewayService alipayGatewayService;
    @Autowired
    private PaymentMapper paymentMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private PaymentNotifyEventMapper notifyEventMapper;
    @Autowired
    private PaymentEventPublisher paymentEventPublisher;
    /** 业务指标埋点（/actuator/prometheus）：支付宝异步通知的成败与原因码 */
    @Autowired
    private BusinessMetrics businessMetrics;

    @PostMapping(value = "/api/payments/alipay/notify", produces = "text/plain;charset=UTF-8")
    public String notify(HttpServletRequest request) {
        Map<String, String> params = collect(request);
        try {
            if (!alipayGatewayService.enabled() || !alipayGatewayService.verify(params)) {
                log.warn("支付宝通知验签失败 notifyId={}", params.get("notify_id"));
                return fail("SIGN_INVALID");
            }
            if (!alipayGatewayService.appId().equals(params.get("app_id"))) {
                log.warn("支付宝通知 app_id 不匹配 outTradeNo={}", params.get("out_trade_no"));
                return fail("APP_ID_MISMATCH");
            }
            Payment payment = findPayment(params.get("out_trade_no"));
            if (payment == null) {
                log.warn("支付宝通知未找到支付单 outTradeNo={}", params.get("out_trade_no"));
                return fail("PAYMENT_NOT_FOUND");
            }
            Order order = orderMapper.selectById(payment.getOrderId());
            if (order == null) {
                return fail("ORDER_NOT_FOUND");
            }
            if (!amountEquals(payment.getAmount(), params.get("total_amount"))) {
                log.warn("支付宝通知金额不一致 outTradeNo={} expected={} actual={}",
                        payment.getPayNo(), payment.getAmount(), params.get("total_amount"));
                return fail("AMOUNT_MISMATCH");
            }
            if (alipayGatewayService.sellerConfigured()
                    && !alipayGatewayService.sellerMatches(params.get("seller_id"), params.get("seller_email"))) {
                log.warn("支付宝通知收款方不匹配 outTradeNo={}", payment.getPayNo());
                return fail("SELLER_MISMATCH");
            }
            if (isBlank(params.get("notify_id"))) {
                return fail("NOTIFY_ID_MISSING");
            }
            // 已处理过的通知直接确认；事件在处理成功后落库，避免「处理失败但事件已占位 → 重试被误判成功」
            PaymentNotifyEvent existing = notifyEventMapper.selectOne(
                    new LambdaQueryWrapper<PaymentNotifyEvent>()
                            .eq(PaymentNotifyEvent::getNotifyId, params.get("notify_id"))
                            .last("limit 1"));
            if (existing != null) {
                // 重复通知：支付宝重试会走到这里，单列一个原因码，避免和真实成功混在一起看
                businessMetrics.paymentNotify("ALIPAY", true, "DUPLICATE");
                return "success";
            }
            if (isPaidNotification(params)) {
                // 不按本地支付单状态过滤：本地 FAILED 可能只是取消/切渠道写入的，
                // 是否真正收到钱由确认处理器向渠道核实后决定补确认还是原路退款。
                paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                        .eq(Payment::getId, payment.getId())
                        .eq(Payment::getChannel, "ALIPAY")
                        .set(Payment::getTransactionId, params.get("trade_no")));
                paymentEventPublisher.publishConfirmed(order.getUserId(), payment.getPayNo());
            }
            PaymentNotifyEvent event = new PaymentNotifyEvent();
            event.setNotifyId(params.get("notify_id"));
            event.setTradeNo(params.get("trade_no"));
            event.setOutTradeNo(payment.getPayNo());
            event.setTradeStatus(params.get("trade_status"));
            event.setAppId(params.get("app_id"));
            event.setRawParams(sanitizedJson(params));
            event.setCreatedAt(LocalDateTime.now());
            try {
                notifyEventMapper.insert(event);
            } catch (DuplicateKeyException duplicate) {
                // 并发同通知：业务处理本身幂等，重复插入按成功处理
            }
            businessMetrics.paymentNotify("ALIPAY", true, "OK");
            return "success";
        } catch (Exception e) {
            log.warn("支付宝通知处理异常 outTradeNo={}: {}", params.get("out_trade_no"), e.getMessage());
            return fail("EXCEPTION");
        }
    }

    /**
     * 通知失败统一出口：返回支付宝要求的 {@code fail} 文本，同时按固定原因码打点。
     * 原因码必须是有限枚举（不要拼异常 message），否则 Prometheus 标签基数会随请求内容膨胀。
     */
    private String fail(String reason) {
        businessMetrics.paymentNotify("ALIPAY", false, reason);
        return "fail";
    }

    @GetMapping(value = "/api/payments/alipay/return", produces = "text/html;charset=UTF-8")
    public String returnPage(HttpServletRequest request) {
        Map<String, String> params = collect(request);
        String outTradeNo = params.get("out_trade_no");
        if (outTradeNo == null || outTradeNo.isBlank()) {
            return page("支付结果", "缺少支付参数", null);
        }
        Payment payment = findPayment(outTradeNo);
        Order order = payment == null ? null : orderMapper.selectById(payment.getOrderId());
        String orderNo = order == null ? null : order.getOrderNo();
        if (payment == null || order == null || !alipayGatewayService.enabled()) {
            return page("支付结果", "支付单不存在或支付宝通道未配置", null);
        }
        if (!alipayGatewayService.verify(params)) {
            return page("支付结果", "支付回跳校验失败，请以订单页状态为准", orderNo);
        }
        AlipayGatewayService.QueryResult query = alipayGatewayService.query(payment.getPayNo());
        if (query.paid()) {
            try {
                paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                        .eq(Payment::getId, payment.getId())
                        .eq(Payment::getChannel, "ALIPAY")
                        .set(Payment::getTransactionId, query.tradeNo()));
                paymentEventPublisher.publishConfirmed(order.getUserId(), payment.getPayNo());
            } catch (Exception e) {
                log.warn("支付宝回跳后确认失败 payNo={}: {}", payment.getPayNo(), e.getMessage());
            }
            return page("支付成功", "支付宝支付已完成，订单状态已更新。", orderNo);
        }
        if ("WAIT_BUYER_PAY".equals(query.tradeStatus()) || query.tradeStatus() == null) {
            return page("正在确认支付结果", "尚未收到支付宝支付成功结果，请稍后在订单页查看。", orderNo);
        }
        return page("支付未完成", "支付宝交易状态：" + query.tradeStatus(), orderNo);
    }

    private Payment findPayment(String outTradeNo) {
        if (outTradeNo == null || outTradeNo.isBlank()) {
            return null;
        }
        return paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, outTradeNo).last("limit 1"));
    }

    private static Map<String, String> collect(HttpServletRequest request) {
        Map<String, String> params = new HashMap<>();
        request.getParameterMap().forEach((name, values) ->
                params.put(name, String.join(",", values)));
        return params;
    }

    private static boolean isPaidNotification(Map<String, String> params) {
        boolean paid = "TRADE_SUCCESS".equals(params.get("trade_status"))
                || "TRADE_FINISHED".equals(params.get("trade_status"));
        return paid && isBlank(params.get("out_biz_no"))
                && isBlank(params.get("gmt_refund")) && isBlank(params.get("refund_fee"));
    }

    private static boolean amountEquals(BigDecimal expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        try {
            return expected.compareTo(new BigDecimal(actual)) == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** 只落幂等/对账所需字段，避免把买家账号等 PII 写入通知流水。 */
    private static String sanitizedJson(Map<String, String> params) {
        try {
            Map<String, String> safe = new HashMap<>();
            for (String key : new String[]{"notify_type", "notify_id", "trade_no", "out_trade_no",
                    "trade_status", "total_amount", "app_id", "seller_id", "seller_email", "gmt_payment"}) {
                if (params.containsKey(key)) {
                    safe.put(key, params.get(key));
                }
            }
            return MAPPER.writeValueAsString(safe);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static String page(String title, String message, String orderNo) {
        String link = orderNo == null || orderNo.isBlank()
                ? "/orders"
                : "/order/" + orderNo;
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + escape(title) + " - 鲜达生鲜</title>"
                + "<style>body{margin:0;background:#f4f8f5;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif;color:#1f2d24}"
                + ".box{max-width:480px;margin:18vh auto;background:#fff;border-radius:16px;padding:36px 28px;text-align:center;"
                + "box-shadow:0 10px 30px rgba(13,128,54,.08)}h1{font-size:22px;margin:0 0 12px}p{color:#5b6b60;line-height:1.7}"
                + "a{display:inline-block;margin-top:18px;padding:10px 22px;border-radius:20px;background:#0d8036;color:#fff;text-decoration:none}"
                + "</style></head><body><div class=\"box\"><h1>" + escape(title) + "</h1><p>"
                + escape(message) + "</p><a href=\"" + link + "\">查看订单</a></div></body></html>";
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
