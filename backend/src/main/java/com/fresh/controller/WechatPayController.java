package com.fresh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fresh.common.BizException;
import com.fresh.common.ClientIpResolver;
import com.fresh.common.Result;
import com.fresh.common.PaymentEventPublisher;
import com.fresh.common.UserContext;
import com.fresh.dto.PaymentVO;
import com.fresh.entity.Order;
import com.fresh.entity.Payment;
import com.fresh.entity.PaymentNotifyEvent;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.PaymentNotifyEventMapper;
import com.fresh.service.PaymentService;
import com.fresh.service.WechatPayGatewayService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 微信支付接口（APIv3）。
 *
 * <p>Native 扫码为主、H5 为辅。统一入口：</p>
 * <ul>
 *   <li>{@code POST /api/payments/wechat/prepay} 统一下单（返回 code_url / h5_url）；</li>
 *   <li>{@code POST /api/payments/wechat/notify} 支付回调（验签 + 解密 + 幂等）；</li>
 *   <li>{@code POST /api/payments/wechat/refund-notify} 退款回调；</li>
 *   <li>{@code GET /api/payments/wechat/query/{payNo}} 查单；</li>
 *   <li>{@code POST /api/payments/wechat/close/{payNo}} 关单。</li>
 * </ul>
 *
 * <p>未配置商户凭证时 {@link WechatPayGatewayService#enabled()} 为 false：下单返回
 * {@code mockwechat://} 假二维码并在响应里 mock=true，回调入口返回 503，绝不伪造真实支付。</p>
 */
@RestController
@RequestMapping("/api/payments/wechat")
public class WechatPayController {

    private static final Logger log = LoggerFactory.getLogger(WechatPayController.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    private PaymentService paymentService;
    @Autowired
    private WechatPayGatewayService wechatPayGatewayService;
    @Autowired
    private PaymentMapper paymentMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private PaymentNotifyEventMapper notifyEventMapper;
    @Autowired
    private PaymentEventPublisher paymentEventPublisher;

    /** 统一预下单：NATIVE（默认，PC 扫码）/ H5（移动浏览器） */
    @PostMapping("/prepay")
    public Result<PaymentVO> prepay(@RequestBody @Valid PrepayForm form, HttpServletRequest request) {
        String tradeType = form.getTradeType() == null || form.getTradeType().isBlank()
                ? "NATIVE" : form.getTradeType().trim().toUpperCase(Locale.ROOT);
        if (!"NATIVE".equals(tradeType) && !"H5".equals(tradeType)) {
            throw new BizException("tradeType 仅支持 NATIVE / H5");
        }
        String channel = "H5".equals(tradeType) ? "WECHAT_H5" : "WECHAT";
        return Result.success(paymentService.create(currentUserId(), form.getOrderId(), channel,
                ClientIpResolver.resolve(request)));
    }

    /** 微信支付结果回调（微信服务器调用，验签失败/未配置一律 fail-closed） */
    @PostMapping(value = "/notify", produces = "application/json;charset=UTF-8")
    public ResponseEntity<Map<String, String>> notify(
            @RequestHeader(value = "Wechatpay-Serial", required = false) String serial,
            @RequestHeader(value = "Wechatpay-Nonce", required = false) String nonce,
            @RequestHeader(value = "Wechatpay-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "Wechatpay-Signature", required = false) String signature,
            @RequestBody(required = false) String body) {
        if (!wechatPayGatewayService.enabled()) {
            return fail(HttpStatus.SERVICE_UNAVAILABLE, "微信支付未配置，当前为 mock 模式");
        }
        try {
            WechatPayGatewayService.NotifyMessage msg = wechatPayGatewayService.parseNotification(
                    serial, nonce, timestamp, signature, body, "TRANSACTION.SUCCESS");
            JsonNode resource = msg.resource();
            if (!"SUCCESS".equals(resource.path("trade_state").asText())) {
                return success("非支付成功状态，已忽略");
            }
            if (!wechatPayGatewayService.mchId().equals(resource.path("mchid").asText())) {
                log.warn("微信支付回调商户号不匹配 outTradeNo={}", resource.path("out_trade_no").asText());
                return fail(HttpStatus.BAD_REQUEST, "商户号不匹配");
            }
            String callbackAppId = resource.path("appid").asText("");
            if (!callbackAppId.isBlank() && !callbackAppId.equals(wechatPayGatewayService.appId())) {
                log.warn("微信支付回调 AppID 不匹配 outTradeNo={}", resource.path("out_trade_no").asText());
                return fail(HttpStatus.BAD_REQUEST, "AppID 不匹配");
            }
            String outTradeNo = resource.path("out_trade_no").asText("");
            Payment payment = findPayment(outTradeNo);
            if (payment == null) {
                log.warn("微信支付回调未找到支付单 outTradeNo={}", outTradeNo);
                return fail(HttpStatus.NOT_FOUND, "支付单不存在");
            }
            long totalFen = resource.path("amount").path("total").asLong(-1);
            if (!amountMatches(payment.getAmount(), totalFen)) {
                log.warn("微信支付回调金额不一致 outTradeNo={} expected={} actualFen={}",
                        outTradeNo, payment.getAmount(), totalFen);
                return fail(HttpStatus.BAD_REQUEST, "金额不一致");
            }
            if (notifyHandled(msg.notifyId())) {
                return success("重复通知，已忽略");
            }
            Order order = orderMapper.selectById(payment.getOrderId());
            if (order == null) {
                return fail(HttpStatus.NOT_FOUND, "订单不存在");
            }
            String transactionId = resource.path("transaction_id").asText("");
            if (!transactionId.isBlank()) {
                paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                        .eq(Payment::getId, payment.getId())
                        .set(Payment::getTransactionId, transactionId));
            }
            // 幂等入账：PaymentConfirmProcessor 内部以订单/支付单 CAS 抢占
            paymentEventPublisher.publishConfirmed(order.getUserId(), outTradeNo);
            recordNotify(msg, transactionId, outTradeNo, "SUCCESS", callbackAppId,
                    sanitizedPaymentJson(resource));
            return success("成功");
        } catch (WechatPayGatewayService.NotifyVerifyException e) {
            log.warn("微信支付回调验签失败: {}", e.getMessage());
            return fail(HttpStatus.UNAUTHORIZED, "验签失败");
        } catch (Exception e) {
            log.warn("微信支付回调处理异常: {}", e.getMessage());
            return fail(HttpStatus.INTERNAL_SERVER_ERROR, "处理失败");
        }
    }

    /** 微信退款结果回调 */
    @PostMapping(value = "/refund-notify", produces = "application/json;charset=UTF-8")
    public ResponseEntity<Map<String, String>> refundNotify(
            @RequestHeader(value = "Wechatpay-Serial", required = false) String serial,
            @RequestHeader(value = "Wechatpay-Nonce", required = false) String nonce,
            @RequestHeader(value = "Wechatpay-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "Wechatpay-Signature", required = false) String signature,
            @RequestBody(required = false) String body) {
        if (!wechatPayGatewayService.enabled()) {
            return fail(HttpStatus.SERVICE_UNAVAILABLE, "微信支付未配置，当前为 mock 模式");
        }
        try {
            WechatPayGatewayService.NotifyMessage msg = wechatPayGatewayService.parseNotification(
                    serial, nonce, timestamp, signature, body, "REFUND.SUCCESS");
            JsonNode resource = msg.resource();
            if (!wechatPayGatewayService.mchId().equals(resource.path("mchid").asText())) {
                return fail(HttpStatus.BAD_REQUEST, "商户号不匹配");
            }
            String outTradeNo = resource.path("out_trade_no").asText("");
            String outRefundNo = resource.path("out_refund_no").asText("");
            Payment payment = findPayment(outTradeNo);
            if (payment == null) {
                return fail(HttpStatus.NOT_FOUND, "支付单不存在");
            }
            if (notifyHandled(msg.notifyId())) {
                return success("重复通知，已忽略");
            }
            String refundStatus = resource.path("refund_status").asText("");
            if ("SUCCESS".equals(refundStatus)) {
                BigDecimal refunded = payment.getRefundAmount() == null
                        ? BigDecimal.ZERO : payment.getRefundAmount();
                String target = refunded.compareTo(nz(payment.getAmount())) >= 0
                        ? "REFUNDED" : "PARTIALLY_REFUNDED";
                paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                        .eq(Payment::getId, payment.getId())
                        .in(Payment::getStatus, "REFUNDING", "SUCCESS", "PARTIALLY_REFUNDED", "REFUNDED")
                        .set(Payment::getStatus, target)
                        .set(Payment::getRefundTime, LocalDateTime.now()));
            } else {
                // CLOSED / ABNORMAL：资金未确认退回，保持 REFUNDING 等人工核对
                log.error("微信退款回调非成功状态 outTradeNo={} outRefundNo={} status={}",
                        outTradeNo, outRefundNo, refundStatus);
            }
            recordNotify(msg, resource.path("refund_id").asText(""), outTradeNo,
                    refundStatus, "", sanitizedRefundJson(resource));
            return success("成功");
        } catch (WechatPayGatewayService.NotifyVerifyException e) {
            log.warn("微信退款回调验签失败: {}", e.getMessage());
            return fail(HttpStatus.UNAUTHORIZED, "验签失败");
        } catch (Exception e) {
            log.warn("微信退款回调处理异常: {}", e.getMessage());
            return fail(HttpStatus.INTERNAL_SERVER_ERROR, "处理失败");
        }
    }

    /** 查单：本地状态 + 微信实时状态（未配置时只返回 mock 本地状态） */
    @GetMapping("/query/{payNo}")
    public Result<Map<String, Object>> query(@PathVariable String payNo) {
        Payment payment = requireOwnedPayment(payNo);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", wechatPayGatewayService.enabled());
        data.put("payNo", payment.getPayNo());
        data.put("localStatus", payment.getStatus());
        data.put("mock", payment.getMock());
        data.put("amount", payment.getAmount());
        data.put("transactionId", payment.getTransactionId());
        if (wechatPayGatewayService.enabled() && !Integer.valueOf(1).equals(payment.getMock())) {
            WechatPayGatewayService.QueryResult q = wechatPayGatewayService.query(payment.getPayNo());
            data.put("queryOk", q.ok());
            data.put("tradeState", q.tradeState());
            data.put("subCode", q.subCode());
            data.put("subMessage", q.subMsg());
            if (q.paid()) {
                data.put("transactionId", q.transactionId());
                compensatePaid(payment, q.transactionId());
            }
        }
        return Result.success(data);
    }

    /** 关单：真实渠道调用微信关单；mock 单直接本地关闭 */
    @PostMapping("/close/{payNo}")
    public Result<Map<String, Object>> close(@PathVariable String payNo) {
        Payment payment = requireOwnedPayment(payNo);
        boolean mock = Integer.valueOf(1).equals(payment.getMock());
        boolean closed;
        if (mock || !wechatPayGatewayService.enabled()) {
            closed = true;
            log.info("[mock] 微信支付关单（未发起真实请求）: payNo={}", payNo);
        } else {
            closed = wechatPayGatewayService.close(payNo);
        }
        if (closed) {
            paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                    .eq(Payment::getId, payment.getId())
                    .eq(Payment::getStatus, "PENDING")
                    .set(Payment::getStatus, "FAILED"));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("payNo", payNo);
        data.put("closed", closed);
        data.put("mock", mock);
        data.put("localStatus", paymentMapper.selectById(payment.getId()).getStatus());
        return Result.success(data);
    }

    /** 通道状态（不含任何密钥）：前端据此展示真实/演示标识 */
    @GetMapping("/status")
    public Result<Map<String, Object>> status() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", wechatPayGatewayService.enabled());
        data.put("mockMode", wechatPayGatewayService.mockMode());
        data.put("mchIdConfigured", wechatPayGatewayService.mchId() != null
                && !wechatPayGatewayService.mchId().isBlank());
        data.put("nativeNotifyConfigured", wechatPayGatewayService.notifyUrl() != null
                && !wechatPayGatewayService.notifyUrl().isBlank());
        return Result.success(data);
    }

    private void compensatePaid(Payment payment, String transactionId) {
        if (!"PENDING".equals(payment.getStatus())) {
            return;
        }
        Order order = orderMapper.selectById(payment.getOrderId());
        if (order == null) {
            return;
        }
        paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getId, payment.getId())
                .eq(Payment::getStatus, "PENDING")
                .set(Payment::getTransactionId, transactionId));
        try {
            paymentEventPublisher.publishConfirmed(order.getUserId(), payment.getPayNo());
        } catch (BizException e) {
            log.warn("微信查单已支付但本地确认失败 payNo={}: {}", payment.getPayNo(), e.getMessage());
        }
    }

    private Payment findPayment(String payNo) {
        if (payNo == null || payNo.isBlank()) {
            return null;
        }
        return paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, payNo).last("limit 1"));
    }

    private Payment requireOwnedPayment(String payNo) {
        Payment payment = findPayment(payNo);
        Long userId = currentUserId();
        Order order = payment == null ? null : orderMapper.selectById(payment.getOrderId());
        if (payment == null || order == null || !order.getUserId().equals(userId)) {
            throw new BizException("支付单不存在");
        }
        return payment;
    }

    private boolean notifyHandled(String notifyId) {
        if (notifyId == null || notifyId.isBlank()) {
            return false;
        }
        return notifyEventMapper.selectOne(new LambdaQueryWrapper<PaymentNotifyEvent>()
                .eq(PaymentNotifyEvent::getNotifyId, notifyId).last("limit 1")) != null;
    }

    private void recordNotify(WechatPayGatewayService.NotifyMessage msg, String tradeNo,
                              String outTradeNo, String status, String appId, String rawJson) {
        PaymentNotifyEvent event = new PaymentNotifyEvent();
        event.setNotifyId(msg.notifyId());
        event.setTradeNo(tradeNo);
        event.setOutTradeNo(outTradeNo);
        event.setTradeStatus(status);
        event.setAppId(appId);
        event.setRawParams(rawJson);
        event.setCreatedAt(LocalDateTime.now());
        try {
            notifyEventMapper.insert(event);
        } catch (DuplicateKeyException duplicate) {
            // 并发同通知：业务处理本身幂等，重复插入按成功处理
        }
    }

    private static boolean amountMatches(BigDecimal expected, long actualFen) {
        if (expected == null || actualFen < 0) {
            return false;
        }
        try {
            long expectedFen = expected.movePointRight(2).longValueExact();
            return expectedFen == actualFen;
        } catch (ArithmeticException e) {
            return false;
        }
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /** 只落幂等/对账所需字段，避免把 openid 等个人信息写入通知流水 */
    private static String sanitizedPaymentJson(JsonNode resource) {
        Map<String, Object> safe = new LinkedHashMap<>();
        putIfPresent(safe, "mchid", resource);
        putIfPresent(safe, "appid", resource);
        putIfPresent(safe, "out_trade_no", resource);
        putIfPresent(safe, "transaction_id", resource);
        putIfPresent(safe, "trade_state", resource);
        putIfPresent(safe, "trade_type", resource);
        putIfPresent(safe, "success_time", resource);
        safe.put("total", resource.path("amount").path("total").asLong());
        try {
            return MAPPER.writeValueAsString(safe);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static String sanitizedRefundJson(JsonNode resource) {
        Map<String, Object> safe = new LinkedHashMap<>();
        putIfPresent(safe, "mchid", resource);
        putIfPresent(safe, "out_trade_no", resource);
        putIfPresent(safe, "out_refund_no", resource);
        putIfPresent(safe, "refund_id", resource);
        putIfPresent(safe, "refund_status", resource);
        safe.put("refund", resource.path("amount").path("refund").asLong());
        try {
            return MAPPER.writeValueAsString(safe);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static void putIfPresent(Map<String, Object> target, String key, JsonNode source) {
        String value = source.path(key).asText("");
        if (!value.isEmpty()) {
            target.put(key, value);
        }
    }

    private static ResponseEntity<Map<String, String>> success(String message) {
        return ResponseEntity.ok(Map.of("code", "SUCCESS", "message", message));
    }

    private static ResponseEntity<Map<String, String>> fail(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("code", "FAIL", "message", message));
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return userId;
    }

    @Data
    public static class PrepayForm {
        @NotNull(message = "订单不能为空")
        private Long orderId;
        /** NATIVE（默认）/ H5 */
        private String tradeType;
    }
}
