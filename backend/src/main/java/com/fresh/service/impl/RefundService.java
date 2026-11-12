package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.RefundLine;
import com.fresh.entity.AfterSaleTicket;
import com.fresh.entity.Invoice;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.OrderRefund;
import com.fresh.entity.OrderRefundItem;
import com.fresh.entity.Payment;
import com.fresh.entity.Product;
import com.fresh.entity.SalesDaily;
import com.fresh.mapper.AfterSaleTicketMapper;
import com.fresh.mapper.InvoiceMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.OrderRefundItemMapper;
import com.fresh.mapper.OrderRefundMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.AlipayGatewayService;
import com.fresh.service.BatchStockService;
import com.fresh.service.CouponService;
import com.fresh.service.MemberService;
import com.fresh.service.MerchantFundService;
import com.fresh.service.NotificationService;
import com.fresh.service.OrderStateMachine;
import com.fresh.service.ParticipationCleaner;
import com.fresh.service.RiderCapacityService;
import com.fresh.service.StockLogService;
import com.fresh.service.WechatPayGatewayService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 退款/取消回补职责：申请、审核、执行（全额/部分）、赔付与补偿天花板。
 *
 * <p>状态迁移交给 {@link OrderStateMachine}；本类负责退款链路的编排与资产回退，
 * 由 {@code OrderServiceImpl} 作为门面转发。事务边界与原实现保持一致。</p>
 */
@Service
public class RefundService {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(RefundService.class);

    @Value("${refund.after-sale-days:7}")
    private int afterSaleDays;

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private OrderItemMapper orderItemMapper;

    @Autowired
    private OrderRefundMapper orderRefundMapper;

    @Autowired
    private OrderRefundItemMapper orderRefundItemMapper;

    @Autowired
    private AfterSaleTicketMapper afterSaleTicketMapper;

    @Autowired
    private PaymentMapper paymentMapper;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private SalesDailyMapper salesDailyMapper;

    @Autowired
    private InvoiceMapper invoiceMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private AlipayGatewayService alipayGatewayService;

    @Autowired
    private WechatPayGatewayService wechatPayGatewayService;

    @Autowired
    private StockLogService stockLogService;

    @Autowired
    private BatchStockService batchStockService;

    @Autowired
    private CouponService couponService;

    @Autowired
    private MemberService memberService;

    @Autowired
    private MerchantFundService merchantFundService;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private ParticipationCleaner participationCleaner;

    @Autowired
    private RiderCapacityService riderCapacityService;

    @Autowired
    private OrderStateMachine orderStateMachine;

    /**
     * 已支付未发货订单的用户自主取消（P1-3）：CAS 抢占 → 支付单置已退款 → 全套资产回退。
     * 与商家审核退款共用 {@link #executeRefundCore}，保证两条退款路径行为一致。
     */
    public void cancelPaidUnshipped(Order order, String reason) {
        cancelPaidUnshipped(order, reason, "用户取消未发货订单，原路退款");
    }

    /**
     * 已支付未发货的取消核心（用户自主取消 P1-3 / 商家主动关单 P2-1 共用）：
     * CAS 抢占（PAID 且未发货）→ 订单置取消并标记已退款 → 复用退款执行核心回退全部资产。
     *
     * @param auditRemark 写入 refund_audit_remark 的说明，区分操作来源（用户/商家）
     */
    public void cancelPaidUnshipped(Order order, String reason, String auditRemark) {
        // 已有退款在审时不得再开第二笔（剩余可退额度不扣待审核退款，会重复退）
        if ("APPLIED".equals(order.getRefundStatus()) || "APPROVED".equals(order.getRefundStatus())) {
            throw new BizException("退款申请正在审核中，请勿重复申请");
        }
        String refundNo = genRefundNo();
        // R-01：取消即退款的金额按「剩余可退」计算——同一订单可能先做过部分退款，
        // 按全量实付再退一次会超出累计实付额（资损）。无剩余可退时拒绝取消。
        // 售后赔付（COMP 支付单）同样占用实付额度：补偿过再取消时只退赔付之外的剩余额，
        // 否则同一笔钱会被「赔一次 + 退一次」重复支出（平台多付）。
        BigDecimal refundAmount = compensableRemaining(order);
        if (refundAmount.signum() <= 0) {
            throw new BizException("该订单已无可退金额，无需取消");
        }
        LocalDateTime now = LocalDateTime.now();
        // CAS：仅 PAID 且未发货（shipTime 为空）才允许取消，防与发货/退款审核并发双扣
        int rows = orderStateMachine.cancelPaidUnshipped(order, reason, refundNo, refundAmount, now, auditRemark);
        if (rows == 0) {
            throw new BizException("订单状态已变更（可能已发货或已退款），请刷新后重试");
        }
        // 复用退款执行核心：支付单置已退款 + 库存/名额/券/积分/销量回退
        executeRefundCore(order, refundNo, refundAmount, now, reason, true);
    }

    /** 回补订单预占的库存（取消/超时调用，全额回补） */
    public void restoreStock(Long orderId, String orderNo, String reason) {
        restoreStock(orderId, orderNo, reason, Collections.emptyMap());
    }

    /**
     * 回补订单预占的库存（取消/超时/退款调用）。
     *
     * @param refundedQty 各订单行已退数量（退款场景传入；取消/超时场景传空表）——
     *                    只回补剩余数量，避免部分退款后再退剩余时重复回补（R-01）
     */
    private void restoreStock(Long orderId, String orderNo, String reason, Map<Long, Integer> refundedQty) {
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, orderId));
        Map<Long, Product> products = loadProducts(items.stream().map(OrderItem::getProductId).distinct().toList());
        for (OrderItem it : items) {
            int remain = nzInt(it.getQuantity())
                    - (refundedQty == null ? 0 : refundedQty.getOrDefault(it.getId(), 0));
            if (remain <= 0) {
                continue; // 该行已在之前的部分退款中全部退过，无剩余可回补
            }
            // 产地直发（DROPSHIP）商品下单时未占用库存，取消/退款也不得回补，
            // 否则会凭空增加 stock 与批次可用量，长期累积后导致超卖。
            if (isDropship(products.get(it.getProductId()))) {
                continue;
            }
            productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, it.getProductId())
                    .setSql("stock = stock + " + remain));
            // 记账：取消/超时/退款回补入库
            stockLogService.record(it.getProductId(), remain, "ORDER_CANCEL",
                    orderNo, reason == null || reason.isBlank() ? "取消回补库存" : reason, null);
            // 批次回补：优先回到原批次（历史订单无台账时补回补批次）
            batchStockService.restoreForOrderItem(it.getId(), it.getProductId(), remain);
        }
    }

    /** 批量取商品（取消/退款回补时用于判定履约模式） */
    private Map<Long, Product> loadProducts(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
    }

    /** 产地直发：下单不占库存，取消/退款也不能回补库存 */
    private boolean isDropship(Product product) {
        return product != null && "DROPSHIP".equals(product.getFulfillmentMode());
    }

    /**
     * 汇总该订单历史已退款单中各订单行的已退数量（R-01 增量核算基线）。
     * 只统计状态为 REFUNDED 的退款单——当前正在执行的退款单仍是 APPLIED，不会把自己算进去。
     */
    private Map<Long, Integer> refundedQtyByItem(Long orderId) {
        List<OrderRefund> history = orderRefundMapper.selectList(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getOrderId, orderId)
                .eq(OrderRefund::getStatus, "REFUNDED"));
        Map<Long, Integer> qty = new java.util.HashMap<>();
        if (history.isEmpty()) {
            return qty;
        }
        List<Long> historyIds = history.stream().map(OrderRefund::getId).collect(Collectors.toList());
        for (OrderRefundItem ri : orderRefundItemMapper.selectList(
                new LambdaQueryWrapper<OrderRefundItem>().in(OrderRefundItem::getRefundId, historyIds))) {
            qty.merge(ri.getOrderItemId(), nzInt(ri.getQuantity()), Integer::sum);
        }
        return qty;
    }

    /**
     * 日销汇总逆向：只回退「支付当日」那一行。
     * 正向 PaymentConfirmProcessor.accumulateDailySales 以 (statDate=支付日, productId) 累加，
     * 逆向若只按 productId 过滤会命中该商品全部历史行——实测一次 2 件退款把近 60 天
     * 每天各抽走 2 件、金额各抽走 97.86 元，日均销量与以销定采采购量随之系统性失真（T21）。
     */
    private void rollbackDailySales(Long productId, int qty, BigDecimal amount, LocalDateTime payTime) {
        if (productId == null || qty <= 0 || payTime == null) {
            return; // 未支付过的订单，正向从未累加，无需回退
        }
        BigDecimal amt = amount == null ? BigDecimal.ZERO : amount;
        salesDailyMapper.update(null, new LambdaUpdateWrapper<SalesDaily>()
                .eq(SalesDaily::getProductId, productId)
                .eq(SalesDaily::getStatDate, payTime.toLocalDate())
                .setSql("quantity = GREATEST(quantity - " + qty + ", 0)"
                        + ", amount = GREATEST(amount - " + amt.toPlainString() + ", 0)"));
    }

    /**
     * 支付确认时订单已关闭的补偿退款（H2）。
     *
     * <p>典型场景：支付通知/回查与超时取消并发，订单已被取消、库存已回补，
     * 但支付渠道确实收到了钱。此时不能把订单翻回已支付（货已释放），
     * 必须在独立事务里把支付单置 REFUNDING 并原路退回，避免「钱收了、单没了」。</p>
     *
     * <p>REQUIRES_NEW 的原因：调用方随后会抛业务异常回滚外层事务，补偿必须先行落库。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean refundClosedOrder(String orderNo, String payNo, String reason) {
        Payment payment = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, payNo).last("limit 1"));
        if (payment == null) {
            return false;
        }
        if ("REFUNDED".equals(payment.getStatus())) {
            return true; // 已退款，幂等
        }
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order != null && "CREATED".equals(order.getStatus())) {
            return false; // 订单仍待支付，不应触发退款
        }
        String refundNo = order == null ? "PC" + payNo : "PC" + order.getOrderNo();
        LocalDateTime now = LocalDateTime.now();
        int rows = paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getPayNo, payNo)
                .in(Payment::getStatus, "PENDING", "FAILED", "SUCCESS", "REFUNDING")
                .set(Payment::getStatus, "REFUNDING")
                .set(Payment::getRefundNo, refundNo)
                .set(Payment::getRefundAmount, payment.getAmount())
                .set(Payment::getRefundTime, now));
        if (rows == 0) {
            // 并发下已被其他退款流程置 REFUNDED/REFUNDING
            Payment latest = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                    .eq(Payment::getPayNo, payNo).last("limit 1"));
            return latest != null && ("REFUNDED".equals(latest.getStatus())
                    || "REFUNDING".equals(latest.getStatus()));
        }

        // 真实渠道退款：outRequestNo 复用 refundNo，网络异常/重试可幂等重放。
        // 演示渠道 / mock 单 / 未配置渠道时直接按本地已退款处理（本来就没有真实出金）。
        boolean refunded = true;
        WechatPayGatewayService.RefundResult wxResult =
                wechatRefund(payment, payment.getAmount(), refundNo, reason);
        if (wxResult != null) {
            refunded = wechatRefundConfirmed(wxResult, refundNo);
            if (!refunded) {
                notifyAdminsRefundReview(orderNo, payment.getAmount(), refundNo,
                        "微信网关未受理：" + (wxResult.subMsg() == null ? wxResult.subCode() : wxResult.subMsg()));
            }
        } else if ("ALIPAY".equals(payment.getChannel()) && alipayGatewayService.enabled()) {
            AlipayGatewayService.RefundResult result = alipayGatewayService.refund(
                    payNo, payment.getAmount(), refundNo, reason);
            if (result.success() && "Y".equals(result.fundChange())) {
                refunded = true;
            } else if (result.success()) {
                // fund_change 非 Y 时必须用退款查询确认，不能推断退款成功
                refunded = alipayGatewayService.refundQuery(payNo, refundNo).refundSucceeded();
            } else {
                refunded = false;
            }
            if (!refunded) {
                notifyAdminsRefundReview(orderNo, payment.getAmount(), refundNo,
                        "网关未受理：" + (result.subMsg() == null ? result.subCode() : result.subMsg()));
            }
        }
        if (refunded) {
            paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                    .eq(Payment::getPayNo, payNo)
                    .eq(Payment::getStatus, "REFUNDING")
                    .set(Payment::getStatus, "REFUNDED"));
        } else {
            log.error("订单关闭退款未确认，支付单保持 REFUNDING 待人工核对 payNo={} orderNo={}", payNo, orderNo);
        }

        if (order != null) {
            LambdaUpdateWrapper<Order> uw = new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .eq(Order::getStatus, "CANCELLED")
                    .set(Order::getRefundStatus, refunded ? "REFUNDED" : "REFUNDING")
                    .set(Order::getRefundNo, refundNo)
                    .set(Order::getRefundAmount, payment.getAmount())
                    .set(Order::getRefundReason, reason);
            if (refunded) {
                uw.set(Order::getRefundTime, now);
            }
            orderMapper.update(null, uw);
            // 异常事件告警：订单已关闭却收到钱，即使自动退款成功也要让管理员看到资金链路
            notifyAdminsClosedPaid(orderNo, payment.getAmount(), refundNo, refunded);
            notificationService.create(order.getUserId(), "ORDER", "支付款将原路退回",
                    "订单 " + orderNo + " 已关闭，支付金额 ¥" + payment.getAmount()
                            + " 将原路退回；到账时间以支付渠道为准。",
                    "CLOSED_PAID:" + orderNo, "/order/" + orderNo);
        }
        return true;
    }

    /**
     * P1-2 重复支付自动退款：同一订单/合单已存在另一笔 SUCCESS 支付单时，本笔必须原路退回，
     * 不能再补记为成功（否则用户被重复扣款且账上多一笔收入）。
     *
     * <p>幂等：REFUNDED/REFUNDING 直接返回；只有「确实存在其它成功支付单」才退款，
     * 避免把正常的单笔支付误退。REQUIRES_NEW 保证调用方随后抛业务异常时退款已落库。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean refundDuplicatePayment(String payNo, String reason) {
        Payment payment = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, payNo).last("limit 1"));
        if (payment == null) {
            return false;
        }
        if ("REFUNDED".equals(payment.getStatus()) || "REFUNDING".equals(payment.getStatus())) {
            return true; // 已发起/已完成，幂等
        }
        // 重复判定：同一合单（group_no）或同一订单（order_id）下存在其它成功支付单
        LambdaQueryWrapper<Payment> others = new LambdaQueryWrapper<Payment>()
                .eq(Payment::getStatus, "SUCCESS")
                .ne(Payment::getPayNo, payNo);
        String groupNo = payment.getGroupNo();
        if (groupNo != null && !groupNo.isBlank()) {
            others.eq(Payment::getGroupNo, groupNo);
        } else {
            others.eq(Payment::getOrderId, payment.getOrderId());
        }
        if (paymentMapper.selectList(others).isEmpty()) {
            return false; // 不是重复支付，绝不误退
        }

        String refundNo = "DUP" + payNo;
        String why = reason == null || reason.isBlank() ? "重复支付原路退回" : reason;
        LocalDateTime now = LocalDateTime.now();
        int rows = paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getPayNo, payNo)
                .in(Payment::getStatus, "PENDING", "FAILED", "SUCCESS")
                .set(Payment::getStatus, "REFUNDING")
                .set(Payment::getRefundNo, refundNo)
                .set(Payment::getRefundAmount, payment.getAmount())
                .set(Payment::getRefundTime, now));
        if (rows == 0) {
            Payment latest = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                    .eq(Payment::getPayNo, payNo).last("limit 1"));
            return latest != null && ("REFUNDED".equals(latest.getStatus())
                    || "REFUNDING".equals(latest.getStatus()));
        }

        boolean refunded = true;
        WechatPayGatewayService.RefundResult wxResult =
                wechatRefund(payment, payment.getAmount(), refundNo, why);
        if (wxResult != null) {
            refunded = wechatRefundConfirmed(wxResult, refundNo);
            if (!refunded) {
                notifyAdminsDuplicatePayment(payNo, payment.getAmount(), refundNo, false,
                        "微信网关未受理：" + (wxResult.subMsg() == null ? wxResult.subCode() : wxResult.subMsg()));
            }
        } else if ("ALIPAY".equals(payment.getChannel()) && alipayGatewayService.enabled()) {
            AlipayGatewayService.RefundResult result = alipayGatewayService.refund(
                    payNo, payment.getAmount(), refundNo, why);
            if (result.success() && "Y".equals(result.fundChange())) {
                refunded = true;
            } else if (result.success()) {
                refunded = alipayGatewayService.refundQuery(payNo, refundNo).refundSucceeded();
            } else {
                refunded = false;
            }
            if (!refunded) {
                notifyAdminsDuplicatePayment(payNo, payment.getAmount(), refundNo, false,
                        "网关未受理：" + (result.subMsg() == null ? result.subCode() : result.subMsg()));
            }
        }
        if (refunded) {
            paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                    .eq(Payment::getPayNo, payNo)
                    .eq(Payment::getStatus, "REFUNDING")
                    .set(Payment::getStatus, "REFUNDED"));
            notifyAdminsDuplicatePayment(payNo, payment.getAmount(), refundNo, true, "重复支付自动退款完成");
        } else {
            log.error("重复支付退款未确认，保持 REFUNDING 待人工核对 payNo={}", payNo);
        }
        try {
            notificationService.create(payment.getUserId(), "PAYMENT", "重复支付已退款",
                    "检测到同一订单/合单重复支付 ¥" + payment.getAmount().toPlainString()
                            + "，本笔已" + (refunded ? "原路退回" : "发起退款待渠道确认")
                            + "（退款单 " + refundNo + "），请勿重复付款。",
                    "DUP_REFUND:" + refundNo, "/order");
        } catch (Exception e) {
            log.warn("重复支付用户通知发送失败 payNo={}: {}", payNo, e.getMessage());
        }
        return true;
    }

    /** 重复支付告警：无论自动退款是否成功都要让管理员看到资金链路 */
    private void notifyAdminsDuplicatePayment(String payNo, BigDecimal amount, String refundNo,
                                              boolean refunded, String detail) {
        try {
            for (com.fresh.entity.User admin : userMapper.selectList(
                    new LambdaQueryWrapper<com.fresh.entity.User>()
                            .eq(com.fresh.entity.User::getRole, "ADMIN"))) {
                notificationService.create(admin.getId(), "SYSTEM",
                        refunded ? "重复支付已自动退款" : "重复支付退款待人工核对",
                        String.format("支付单 %s 检测为重复支付 ¥%s，退款单 %s，当前状态：%s。%s",
                                payNo, amount.toPlainString(), refundNo, refunded ? "已退款" : "退款中",
                                detail == null ? "" : detail),
                        "DUP_PAY_ALERT:" + payNo + ":" + admin.getId(), "/admin/finance");
            }
        } catch (Exception e) {
            log.warn("重复支付告警发送失败 payNo={}: {}", payNo, e.getMessage());
        }
    }

    @Transactional
    public void applyRefund(Long userId, String orderNo, String reason, List<RefundLine> lines) {
        applyRefund(userId, orderNo, reason, lines, null);
    }

    @Transactional
    public void applyRefund(Long userId, String orderNo, String reason, List<RefundLine> lines,
                            Long excludeTicketId) {
        Order order = getOwned(userId, orderNo);
        // 准入：已支付未完结（PAID/SHIPPED/DELIVERED）可直接申请；
        // P1-2：已完成订单在售后窗口内（默认 7 天，自收货时间起）也允许申请，
        // 覆盖「确认收货后才发现商品变质」的生鲜高发场景；CREATED 应走取消，
        // CANCELLED/超窗口的 COMPLETED 无退款意义。
        if ("COMPLETED".equals(order.getStatus())) {
            if (afterSaleDays <= 0) {
                throw new BizException("订单已完成，无法申请退款");
            }
            LocalDateTime received = order.getReceiveTime();
            if (received == null || received.isBefore(LocalDateTime.now().minusDays(afterSaleDays))) {
                throw new BizException("订单已完成超过 " + afterSaleDays + " 天，超出售后窗口，无法申请退款");
            }
        } else if (!("PAID".equals(order.getStatus()) || "SHIPPED".equals(order.getStatus())
                || "DELIVERED".equals(order.getStatus()))) {
            throw new BizException("当前订单状态不可申请退款");
        }
        String rs = order.getRefundStatus() == null ? "NONE" : order.getRefundStatus();
        if ("APPLIED".equals(rs) || "APPROVED".equals(rs)) {
            throw new BizException("退款申请审核中，请勿重复提交");
        }

        // ===== P3-1：按行计价（lines 为空即整单全额）=====
        List<OrderItem> allItems = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        if (allItems.isEmpty()) {
            throw new BizException("订单没有商品明细，无法申请退款");
        }
        // 历史已完成退款单（APPLIED/REJECTED 不计，否则并发申请会重复占用可退额度）
        List<OrderRefund> history = orderRefundMapper.selectList(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getOrderId, order.getId())
                .eq(OrderRefund::getStatus, "REFUNDED"));
        BigDecimal alreadyPaid = BigDecimal.ZERO;
        BigDecimal alreadyGoods = BigDecimal.ZERO;
        Map<Long, Integer> refundedQty = new java.util.HashMap<>();
        List<Long> historyIds = new ArrayList<>();
        for (OrderRefund h : history) {
            alreadyPaid = alreadyPaid.add(nz(h.getAmount()));
            historyIds.add(h.getId());
        }
        if (!historyIds.isEmpty()) {
            for (OrderRefundItem ri : orderRefundItemMapper.selectList(
                    new LambdaQueryWrapper<OrderRefundItem>().in(OrderRefundItem::getRefundId, historyIds))) {
                alreadyGoods = alreadyGoods.add(nz(ri.getPrice())
                        .multiply(BigDecimal.valueOf(nzInt(ri.getQuantity()))));
                refundedQty.merge(ri.getOrderItemId(), nzInt(ri.getQuantity()), Integer::sum);
            }
        }
        // 售后工单占用：PENDING/REFUNDING/REFUNDED 且命中同一明细的工单，既占件数也占金额。
        // 已走「行退款」并到账的工单（refundNo 对应 REFUNDED 退款单）已计入上面的 refundedQty/
        // alreadyPaid，这里必须排除，否则同一笔退款会被算两次；当前正在处理的工单由调用方排除。
        Set<String> refundedNos = history.stream().map(OrderRefund::getRefundNo)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, BigDecimal> compensatedByItem = new HashMap<>();
        List<AfterSaleTicket> occupiedTickets = afterSaleTicketMapper.selectList(
                new LambdaQueryWrapper<AfterSaleTicket>()
                        .eq(AfterSaleTicket::getOrderId, order.getId())
                        .in(AfterSaleTicket::getStatus, "PENDING", "REFUNDING", "REFUNDED")
                        .isNotNull(AfterSaleTicket::getOrderItemId));
        for (AfterSaleTicket t : occupiedTickets) {
            if (excludeTicketId != null && excludeTicketId.equals(t.getId())) {
                continue;
            }
            if (t.getRefundNo() != null && refundedNos.contains(t.getRefundNo())) {
                continue;
            }
            // 缺重补差（WEIGHT）不涉及退货，不占用可退件数；但赔付金额要占该行可退额度
            if (!"WEIGHT".equals(t.getType())) {
                refundedQty.merge(t.getOrderItemId(), nzInt(t.getQuantity()), Integer::sum);
            }
            compensatedByItem.merge(t.getOrderItemId(), ticketOccupiedAmount(t), BigDecimal::add);
        }
        BigDecimal payAmount = nz(order.getPayAmount());
        BigDecimal goodsTotal = BigDecimal.ZERO;
        for (OrderItem it : allItems) {
            goodsTotal = goodsTotal.add(nz(it.getPrice()).multiply(BigDecimal.valueOf(nzInt(it.getQuantity()))));
        }
        BigDecimal remainingPay = payAmount.subtract(alreadyPaid).max(BigDecimal.ZERO);
        BigDecimal remainingGoods = goodsTotal.subtract(alreadyGoods).max(BigDecimal.ZERO);
        if (remainingPay.signum() <= 0) {
            throw new BizException("该订单已无可退金额");
        }

        List<OrderRefundItem> refundItems = new ArrayList<>();
        Map<Long, OrderItem> byId = allItems.stream()
                .collect(Collectors.toMap(OrderItem::getId, Function.identity(), (a, b) -> a));
        BigDecimal lineGoods = BigDecimal.ZERO;
        if (lines == null || lines.isEmpty()) {
            // 整单：每行退「剩余可退件数」（支持部分退款后再退剩余）
            for (OrderItem it : allItems) {
                int remain = nzInt(it.getQuantity()) - refundedQty.getOrDefault(it.getId(), 0);
                if (remain <= 0) {
                    continue;
                }
                refundItems.add(newRefundItem(it, remain));
                lineGoods = lineGoods.add(nz(it.getPrice()).multiply(BigDecimal.valueOf(remain)));
            }
        } else {
            // 同一商品可能被拆成多行提交，先按 orderItemId 汇总再校验剩余件数，
            // 否则逐行校验会各自通过、累计退款件数超卖（T4.1：1 件商品退 2 件款）
            Map<Long, Integer> qtyByItem = new java.util.LinkedHashMap<>();
            for (RefundLine line : lines) {
                if (line == null || line.getOrderItemId() == null) {
                    continue;
                }
                int qty = line.getQuantity() == null ? 0 : line.getQuantity();
                if (qty <= 0) {
                    throw new BizException("退款件数必须大于 0");
                }
                qtyByItem.merge(line.getOrderItemId(), qty, Integer::sum);
            }
            for (Map.Entry<Long, Integer> e : qtyByItem.entrySet()) {
                OrderItem it = byId.get(e.getKey());
                if (it == null) {
                    throw new BizException("退款商品不属于该订单");
                }
                int remain = nzInt(it.getQuantity()) - refundedQty.getOrDefault(it.getId(), 0);
                if (e.getValue() > remain) {
                    throw new BizException("「" + it.getProductName() + "」最多可退 " + remain + " 件");
                }
                refundItems.add(newRefundItem(it, e.getValue()));
                lineGoods = lineGoods.add(nz(it.getPrice()).multiply(BigDecimal.valueOf(e.getValue())));
            }
            if (refundItems.isEmpty()) {
                throw new BizException("请选择要退款的商品");
            }
        }
        if (refundItems.isEmpty() || lineGoods.signum() <= 0) {
            throw new BizException("该订单已无可退商品");
        }

        // 行可退上限 = 行货值 - 该行已赔额（售后赔付同一明细后，退款不得让用户合计超过货值）；
        // 退款总额再与各行上限合计取 min，避免「先赔 50 再退 50」双通道重复出金。
        Map<Long, BigDecimal> lineCaps = new HashMap<>();
        BigDecimal capTotal = BigDecimal.ZERO;
        for (OrderRefundItem ri : refundItems) {
            BigDecimal rowGoods = nz(ri.getPrice()).multiply(BigDecimal.valueOf(nzInt(ri.getQuantity())));
            BigDecimal compensated = compensatedByItem.getOrDefault(ri.getOrderItemId(), BigDecimal.ZERO);
            BigDecimal cap = rowGoods.subtract(compensated).max(BigDecimal.ZERO)
                    .setScale(2, RoundingMode.DOWN);
            lineCaps.put(ri.getOrderItemId(), cap);
            capTotal = capTotal.add(cap);
        }
        if (capTotal.signum() <= 0) {
            throw new BizException("选中的商品金额已被售后退款/赔付占用，无可退金额");
        }
        // 全额判定：本次退完所有剩余商品 → 退剩余实付（含运费），走原「退款即取消订单」链路；
        // 否则按实付比例分摊（运费不退——配送成本已实际发生，符合生鲜即时零售惯例）。
        boolean full = remainingGoods.signum() <= 0 || lineGoods.compareTo(remainingGoods) >= 0;
        String kind = full ? "FULL" : "PARTIAL";
        BigDecimal refundAmount = (full ? remainingPay
                : lineGoods.multiply(remainingPay).divide(remainingGoods, 2, RoundingMode.DOWN))
                .min(capTotal);
        if (refundAmount.signum() <= 0) {
            throw new BizException("退款金额计算异常，请联系客服");
        }
        // 分摊到行（末行补差，保证明细合计严格等于退款总额，不产生分位误差），
        // 再逐行按「行货值 - 已赔额」封顶；封顶后以明细合计回写总额。
        BigDecimal allocated = BigDecimal.ZERO;
        BigDecimal allocatedTotal = BigDecimal.ZERO;
        for (int i = 0; i < refundItems.size(); i++) {
            OrderRefundItem ri = refundItems.get(i);
            BigDecimal row = ri.getPrice().multiply(BigDecimal.valueOf(ri.getQuantity()));
            BigDecimal part = (i == refundItems.size() - 1)
                    ? refundAmount.subtract(allocated)
                    : row.multiply(refundAmount).divide(lineGoods, 2, RoundingMode.DOWN);
            BigDecimal cap = lineCaps.getOrDefault(ri.getOrderItemId(), BigDecimal.ZERO);
            if (part.signum() < 0) {
                part = BigDecimal.ZERO;
            }
            if (part.compareTo(cap) > 0) {
                part = cap;
            }
            ri.setAmount(part);
            allocated = allocated.add(part);
            allocatedTotal = allocatedTotal.add(part);
        }
        refundAmount = allocatedTotal;
        if (refundAmount.signum() <= 0) {
            throw new BizException("选中的商品金额已被售后退款/赔付占用，无可退金额");
        }

        String refundNo = genRefundNo();
        // NONE / REJECTED（驳回后可再申请）/ PARTIAL_REFUNDED（部分退款后可再退剩余）→ APPLIED
        int rows = orderStateMachine.claimRefundApplied(order, refundNo,
                reason == null || reason.isBlank() ? "用户申请退款" : reason.trim(),
                refundAmount, LocalDateTime.now());
        if (rows == 0) {
            throw new BizException("退款状态已变更，请刷新后重试");
        }
        // 退款单 + 明细留痕（多次部分退款各一条，可完整审计「哪次退了哪些」）
        OrderRefund refund = new OrderRefund();
        refund.setRefundNo(refundNo);
        refund.setOrderId(order.getId());
        refund.setOrderNo(order.getOrderNo());
        refund.setUserId(order.getUserId());
        refund.setMerchantId(order.getMerchantId());
        refund.setKind(kind);
        refund.setAmount(refundAmount);
        refund.setReason(reason == null || reason.isBlank() ? "用户申请退款" : reason.trim());
        refund.setStatus("APPLIED");
        refund.setApplyTime(LocalDateTime.now());
        orderRefundMapper.insert(refund);
        for (OrderRefundItem ri : refundItems) {
            ri.setRefundId(refund.getId());
            orderRefundItemMapper.insert(ri);
        }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /** 工单已占用的赔付额度：优先 refundDiff（实际赔付额），缺省回落到申请额 */
    private static BigDecimal ticketOccupiedAmount(AfterSaleTicket t) {
        return nz(t.getRefundDiff() != null ? t.getRefundDiff() : t.getApplyAmount());
    }

    private static int nzInt(Integer v) {
        return v == null ? 0 : v;
    }

    private OrderRefundItem newRefundItem(OrderItem it, int qty) {
        OrderRefundItem ri = new OrderRefundItem();
        ri.setOrderItemId(it.getId());
        ri.setProductId(it.getProductId());
        ri.setProductName(it.getProductName());
        ri.setPrice(nz(it.getPrice()));
        ri.setQuantity(qty);
        ri.setAmount(BigDecimal.ZERO);
        return ri;
    }

    @Transactional
    public void auditRefund(Long merchantId, String orderNo, boolean approve, String remark) {
        auditRefund(merchantId, orderNo, approve, remark, true);
    }

    /**
     * 审核退款（notifyUser=false 时由调用方自行发送更精确的业务通知）。
     * 售后极速赔与平台判退都复用了退款内核，若不静默会与工单通知重复触达同一事件。
     */
    @Transactional
    public void auditRefund(Long merchantId, String orderNo, boolean approve, String remark,
                            boolean notifyUser) {
        // 商家数据隔离：订单须属于本店（与 OrderServiceImpl.merchantDetail 的校验口径一致）
        Order owned = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (owned == null || !owned.getMerchantId().equals(merchantId)) {
            throw new BizException("订单不存在或无权查看");
        }
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        String rs = order.getRefundStatus() == null ? "NONE" : order.getRefundStatus();
        if (!"APPLIED".equals(rs)) {
            if ("REFUNDED".equals(rs)) {
                throw new BizException("该订单已退款，请勿重复操作");
            }
            throw new BizException("当前没有待审核的退款申请");
        }
        String auditRemark = remark == null || remark.isBlank() ? (approve ? "同意退款" : "驳回退款") : remark.trim();
        // P3-1：本次退款单（历史单可能没有 order_refund 记录，退回全额逻辑）
        OrderRefund currentRefund = orderRefundMapper.selectOne(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getRefundNo, order.getRefundNo()).last("limit 1"));
        if (!approve) {
            // 驳回：APPLIED → REJECTED，用户可修改原因后再次申请
            int rows = orderStateMachine.rejectRefund(order, auditRemark);
            if (rows == 0) {
                throw new BizException("退款状态已变更，请刷新后重试");
            }
            // 退款单同步驳回，否则该条留痕会永远停在 APPLIED
            if (currentRefund != null) {
                orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                        .eq(OrderRefund::getId, currentRefund.getId())
                        .eq(OrderRefund::getStatus, "APPLIED")
                        .set(OrderRefund::getStatus, "REJECTED")
                        .set(OrderRefund::getAuditRemark, auditRemark)
                        .set(OrderRefund::getAuditTime, LocalDateTime.now()));
            }
            // P2-3：驳回结果主动触达，用户才知道可以补充原因后重新申请
            // R-15（口径已确认）：同订单多次驳回只留最新一条——固定 bizNo + 替换式发送，
            // 不再拼时间戳导致每次驳回各留一条刷屏。
            if (notifyUser) {
                notificationService.replaceByBizNo(order.getUserId(), "ORDER", "退款申请被驳回",
                        "订单 " + order.getOrderNo() + " 的退款申请未通过，商家备注：" + auditRemark
                                + "。您可修改退款原因后重新提交，或申请平台介入。",
                        "REFUND_REJECT:" + order.getOrderNo(),
                        "/order/" + order.getOrderNo() + "?escalate=1");
            }
            return;
        }
        // 同意：先 CAS 抢占 APPLIED → APPROVED（防商家重复点击/两人同时审核双倍退款）
        int claimed = orderStateMachine.approveRefund(order, auditRemark);
        if (claimed == 0) {
            throw new BizException("退款状态已变更，请刷新后重试");
        }
        // 审核时二次封顶：申请提交后订单可能又发生补偿（SLA 超时赔 / 售后 / 平台介入），
        // 本次实退不得超过「实付 - 已退/已补偿」，否则两条资金通道合计会超过实付
        BigDecimal remaining = compensableRemaining(order);
        if (remaining.signum() <= 0) {
            throw new BizException("该订单累计退款/补偿已达实付金额，无法继续退款");
        }
        if (currentRefund != null) {
            BigDecimal wanted = nz(currentRefund.getAmount());
            BigDecimal capped = wanted.min(remaining);
            if (capped.compareTo(wanted) < 0) {
                orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                        .eq(OrderRefund::getId, currentRefund.getId())
                        .set(OrderRefund::getAmount, capped));
                currentRefund.setAmount(capped);
                orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                        .eq(Order::getId, order.getId())
                        .set(Order::getRefundAmount, capped));
                order.setRefundAmount(capped);
            }
        } else if (nz(order.getRefundAmount()).compareTo(remaining) > 0) {
            orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .set(Order::getRefundAmount, remaining));
            order.setRefundAmount(remaining);
        }
        if (currentRefund != null && "PARTIAL".equals(currentRefund.getKind())) {
            executePartialRefund(order, currentRefund, auditRemark, notifyUser);
        } else {
            executeRefund(order, auditRemark, notifyUser);
        }
    }

    @Transactional
    public String platformApproveRefund(String orderNo, String refundNo, String remark) {
        return platformApproveRefund(orderNo, refundNo, remark, true);
    }

    /**
     * 平台判退（notifyUser=false 时由平台工单发一条合并结果，避免同一事件两条通知）。
     */
    @Transactional
    public String platformApproveRefund(String orderNo, String refundNo, String remark, boolean notifyUser) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        if (!"REJECTED".equals(order.getRefundStatus())) {
            throw new BizException("订单退款状态已变化（用户可能已重新申请），请刷新后重新核实");
        }
        OrderRefund refund = orderRefundMapper.selectOne(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getRefundNo, refundNo).last("limit 1"));
        if (refund == null || !"REJECTED".equals(refund.getStatus())) {
            throw new BizException("原退款单不存在或状态已变更，无法执行平台判退");
        }
        String kind = refund.getKind() == null ? "FULL" : refund.getKind();
        // 抢占：REJECTED → APPLIED（最终由执行内核 CAS APPLIED → REFUNDED，防重复退款）
        int orderClaimed = orderStateMachine.approveRefundFromRejected(order, remark);
        if (orderClaimed == 0) {
            throw new BizException("退款状态已变更，请刷新后重试");
        }
        int refundClaimed = orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                .eq(OrderRefund::getId, refund.getId())
                .eq(OrderRefund::getStatus, "REJECTED")
                .set(OrderRefund::getStatus, "APPLIED"));
        if (refundClaimed == 0) {
            throw new BizException("退款单状态已变更，请刷新后重试");
        }
        // 平台判退同样二次封顶：驳回期间可能已发生售后补偿/SLA 赔付
        BigDecimal remaining = compensableRemaining(order);
        if (remaining.signum() <= 0) {
            throw new BizException("该订单累计退款/补偿已达实付金额，无法继续退款");
        }
        if ("PARTIAL".equals(kind)) {
            BigDecimal capped = nz(refund.getAmount()).min(remaining);
            if (capped.compareTo(nz(refund.getAmount())) < 0) {
                orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                        .eq(OrderRefund::getId, refund.getId())
                        .set(OrderRefund::getAmount, capped));
                refund.setAmount(capped);
            }
            executePartialRefund(order, refund, remark, notifyUser);
        } else {
            BigDecimal amount = nz(refund.getAmount()).compareTo(BigDecimal.ZERO) > 0
                    ? nz(refund.getAmount()) : nz(order.getPayAmount());
            amount = amount.min(remaining);
            // 判退金额被二次封顶时同步回写：订单退款额是「用户端已退款」与「组子单可退额度」的计算基数
            orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .set(Order::getRefundAmount, amount));
            executeRefundCore(order, refund.getRefundNo(), amount, LocalDateTime.now(), null, notifyUser);
        }
        return refund.getRefundNo();
    }

    /**
     * 退款执行（商家审核同意后调用，与 CAS 抢占同事务）。
     * 委托 {@link #executeRefundCore}，取消原因默认记为「退款：+退款原因」。
     */
    private void executeRefund(Order order, String auditRemark, boolean notifyUser) {
        String refundNo = order.getRefundNo();
        BigDecimal refundAmount = order.getRefundAmount() != null ? order.getRefundAmount() : order.getPayAmount();
        executeRefundCore(order, refundNo, refundAmount, LocalDateTime.now(), null, notifyUser);
    }

    /**
     * 部分退款执行（P3-1）。
     *
     * <p>与全额退款的关键差异：<b>订单状态保持不变</b>——商品照常发货、已完成订单仍是已完成，
     * 只按退款明细回补对应行的库存、回退对应销量，并按「退款额 / 实付额」的比例退还抵扣积分、
     * 扣回赠送积分。</p>
     *
     * <p>幂等闸门是退款单 {@code APPLIED → REFUNDED} 的 CAS；支付单的退款额是<b>累加</b>的
     * （支持同一订单多次部分退款），累计达到实付额才置 {@code REFUNDED}，否则
     * {@code PARTIALLY_REFUNDED}。</p>
     */
    private void executePartialRefund(Order order, OrderRefund refund, String auditRemark, boolean notifyUser) {
        LocalDateTime now = LocalDateTime.now();
        int claimed = orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                .eq(OrderRefund::getId, refund.getId())
                .eq(OrderRefund::getStatus, "APPLIED")
                .set(OrderRefund::getStatus, "REFUNDED")
                .set(OrderRefund::getAuditRemark, auditRemark)
                .set(OrderRefund::getAuditTime, now)
                .set(OrderRefund::getRefundTime, now));
        if (claimed == 0) {
            throw new BizException("退款单状态已变更，请刷新后重试");
        }
        BigDecimal amount = nz(refund.getAmount());
        List<OrderRefundItem> items = orderRefundItemMapper.selectList(
                new LambdaQueryWrapper<OrderRefundItem>().eq(OrderRefundItem::getRefundId, refund.getId()));

        // 1. 支付单：退款额在 SQL 内自增（并发两笔部分退款各自基于旧值时，读改写会丢一笔）
        // 合单子单按 group_no 定位组支付单，避免非首子单查不到支付记录
        Payment pay = locateRefundPayment(order);
        if (pay == null) {
            throw new BizException("未找到该订单的成功支付记录，无法退款");
        }
        int payUpdated = paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getId, pay.getId())
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED")
                .set(Payment::getRefundNo, refund.getRefundNo())
                .set(Payment::getRefundTime, now)
                .setSql("refund_amount = COALESCE(refund_amount, 0) + " + amount.toPlainString()));
        if (payUpdated == 0) {
            throw new BizException("支付单状态已变更，请刷新后重试");
        }
        Payment paidAfter = paymentMapper.selectById(pay.getId());
        BigDecimal totalRefunded = nz(paidAfter.getRefundAmount());
        // 状态更新以「刚写入的累计额」为 CAS 条件：若期间又有退款累加，交给那一笔决定终态
        paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getId, pay.getId())
                .eq(Payment::getRefundAmount, totalRefunded)
                .set(Payment::getStatus,
                        totalRefunded.compareTo(nz(pay.getAmount())) >= 0 ? "REFUNDED" : "PARTIALLY_REFUNDED"));

        // 2. 订单：状态不动，累计部分退款额同样是 SQL 自增
        orderStateMachine.markPartialRefunded(order, amount, now);

        // 3. 库存回补 + 销量回退（只动退款明细里的行；GREATEST 防风控口径出现负销量）
        //    两条口径必须分开：货已出仓（shipTime 非空）时生鲜「仅退款不退货」，商品不回仓，
        //    回补即库存虚高 → 超卖（R-04，与全额退款第 3 步同一门控）；而销量是需求口径，
        //    退款成交不该再计一次，无论是否发货都要回退（R-06）。
        Map<Long, Product> products = loadProducts(
                items.stream().map(OrderRefundItem::getProductId).distinct().toList());
        for (OrderRefundItem ri : items) {
            int qty = nzInt(ri.getQuantity());
            if (qty <= 0) {
                continue;
            }
            // 产地直发商品下单时未扣库存，退款也不回补（与全额退款 restoreStock 同口径）
            if (order.getShipTime() == null && !isDropship(products.get(ri.getProductId()))) {
                productMapper.update(null, new LambdaUpdateWrapper<Product>()
                        .eq(Product::getId, ri.getProductId())
                        .setSql("stock = stock + " + qty));
                stockLogService.record(ri.getProductId(), qty, "REFUND_PARTIAL",
                        order.getOrderNo(), "部分退款回补库存", null);
                // 批次回补：按订单行台账回到原批次
                batchStockService.restoreForOrderItem(ri.getOrderItemId(), ri.getProductId(), qty);
            }
            productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, ri.getProductId())
                    .setSql("sales = GREATEST(sales - " + qty + ", 0)"));
            rollbackDailySales(ri.getProductId(), qty, nz(ri.getAmount()), order.getPayTime());
        }

        // 4. 积分按比例结算（退款额 / 实付额）
        BigDecimal paid = nz(order.getPayAmount());
        BigDecimal ratio = paid.signum() > 0
                ? amount.divide(paid, 6, RoundingMode.DOWN) : BigDecimal.ZERO;
        if (order.getPointsUsed() != null && order.getPointsUsed() > 0 && ratio.signum() > 0) {
            int pointsBack = BigDecimal.valueOf(order.getPointsUsed()).multiply(ratio)
                    .setScale(0, RoundingMode.DOWN).intValue();
            if (pointsBack > 0) {
                // 带退款单号后缀：后续退剩余时只补差额，累计恰好等于全额退一次（R-01）
                memberService.refundPoints(order.getUserId(), pointsBack, order.getOrderNo(),
                        refund.getRefundNo());
            }
        }
        if (ratio.signum() > 0) {
            memberService.revokeEarnedPointsPartial(order.getUserId(), order.getOrderNo(),
                    ratio, refund.getRefundNo());
        }

        // 5. 商家结算冲回（该单已确认收货入账时才产生负数流水）
        merchantFundService.reverseOnRefund(order.getMerchantId(), order.getOrderNo(), amount,
                refund.getRefundNo());

        // 6. 发票红冲：部分退款后原票金额失真，红冲后可按剩余额重开
        cancelInvoicesOnRefund(order.getId(), "部分退款 ¥" + amount.toPlainString());

        // 7. 真实渠道退款：此前部分退款只改本地台账、从不调网关，用户却收到「已退款」
        //    通知——真实支付场景属于「说退了、钱没退」。outRequestNo 复用退款单号，重试幂等。
        boolean gatewayConfirmed = true;
        WechatPayGatewayService.RefundResult wxPartial =
                wechatRefund(pay, amount, refund.getRefundNo(), auditRemark);
        if (wxPartial != null) {
            gatewayConfirmed = wechatRefundConfirmed(wxPartial, refund.getRefundNo());
            if (!gatewayConfirmed) {
                log.error("微信部分退款失败，本地已标记退款，需人工核对 payNo={} outRefundNo={} status={}",
                        pay.getPayNo(), refund.getRefundNo(), wxPartial.status());
                notifyAdminsRefundReview(order.getOrderNo(), amount, refund.getRefundNo(),
                        "微信网关未受理：" + (wxPartial.subMsg() == null ? wxPartial.subCode() : wxPartial.subMsg()));
            }
        } else if ("ALIPAY".equals(pay.getChannel()) && alipayGatewayService.enabled()) {
            AlipayGatewayService.RefundResult result = alipayGatewayService.refund(
                    pay.getPayNo(), amount, refund.getRefundNo(), auditRemark);
            if (!result.success()) {
                gatewayConfirmed = false;
                log.error("支付宝部分退款失败，本地已标记退款，需人工核对 payNo={} outRequestNo={} subCode={}",
                        pay.getPayNo(), refund.getRefundNo(), result.subCode());
                notifyAdminsRefundReview(order.getOrderNo(), amount, refund.getRefundNo(),
                        "网关未受理：" + (result.subMsg() == null ? result.subCode() : result.subMsg()));
            } else if (!"Y".equals(result.fundChange())) {
                AlipayGatewayService.RefundQueryResult query =
                        alipayGatewayService.refundQuery(pay.getPayNo(), refund.getRefundNo());
                if (query.refundSucceeded()) {
                    log.info("支付宝部分退款查询确认成功 payNo={} outRequestNo={}",
                            pay.getPayNo(), refund.getRefundNo());
                } else {
                    gatewayConfirmed = false;
                    log.warn("支付宝部分退款受理但资金未确认变化，需人工核对 payNo={} outRequestNo={} refundStatus={}",
                            pay.getPayNo(), refund.getRefundNo(), query.refundStatus());
                    notifyAdminsRefundReview(order.getOrderNo(), amount, refund.getRefundNo(),
                            "受理但资金未确认（refundStatus=" + query.refundStatus() + "）");
                }
            }
        }

        // 8. 站内信（bizNo 带退款单号，多次部分退款各通知一次）
        if (notifyUser) {
            String amountText = amount.toPlainString();
            int qty = items.stream().mapToInt(r -> nzInt(r.getQuantity())).sum();
            if (gatewayConfirmed) {
                notificationService.create(order.getUserId(), "ORDER", "部分退款已完成",
                        "订单 " + order.getOrderNo() + " 已部分退款 ¥" + amountText
                                + "（共 " + qty + " 件商品），款项已原路退回，订单其余商品不受影响。退款单号："
                                + refund.getRefundNo(),
                        "REFUND_PART_DONE:" + refund.getRefundNo(), "/order/" + order.getOrderNo());
            } else {
                notificationService.create(order.getUserId(), "ORDER", "部分退款处理中",
                        "订单 " + order.getOrderNo() + " 的部分退款 ¥" + amountText
                                + "（共 " + qty + " 件商品）已提交支付渠道处理，到账时间以渠道为准，"
                                + "订单其余商品不受影响。退款单号：" + refund.getRefundNo(),
                        "REFUND_PART_DONE:" + refund.getRefundNo(), "/order/" + order.getOrderNo());
            }
        }
    }

    /** 退款/赔付后作废该订单的发票（一单一票，作废后按新净额重开）。
     *  APPLIED 也要作废：只红冲 ISSUED 会让「先申请开票、后退款」的票按原实付开出（T14）。 */
    private void cancelInvoicesOnRefund(Long orderId, String remark) {
        invoiceMapper.update(null, new LambdaUpdateWrapper<Invoice>()
                .eq(Invoice::getOrderId, orderId)
                .in(Invoice::getStatus, "APPLIED", "ISSUED")
                .set(Invoice::getStatus, "CANCELLED")
                .set(Invoice::getCancelTime, LocalDateTime.now())
                .set(Invoice::getRemark, remark));
    }

    /**
     * 退款执行核心（商家审核同意 / 用户取消未发货订单两条路径共用）：
     * 1) 支付单 SUCCESS → REFUNDED（CAS，重复执行天然幂等——这是整条链路的幂等闸门）；
     * 2) 订单 → CANCELLED（取消原因默认记为退款原因，走完取消态语义）；
     * 3) 回补预占库存 + 释放秒杀/预售参与名额；
     * 4) 释放优惠券、退还抵扣积分、扣回支付赠送积分；
     * 5) 回退销量与销售日汇总（支付累加的逆向，保持经营数据一致）。
     *
     * @param cancelReasonOverride 非空时用作订单取消原因（用户取消场景传用户原因；
     *                             审核场景传 null，默认「退款：+退款原因」）
     */
    private void executeRefundCore(Order order, String refundNo, BigDecimal refundAmount,
                                   LocalDateTime now, String cancelReasonOverride, boolean notifyUser) {
        // 先定位可退款支付单（后续会改写支付单状态，必须在更新前取渠道）：
        // 合单支付的支付单只挂在首子单的 order_id 上，其余子单必须按 group_no 命中，
        // 否则非首子单退款会查不到支付记录、永久卡在 APPLIED。
        Payment pay = locateRefundPayment(order);
        Payment alipayPaid = pay != null && "ALIPAY".equals(pay.getChannel()) ? pay : null;
        // 1. 支付单退款额累加（同一合单可能被多个子单先后退款，refund_amount 必须是实际累加值）
        // P3-1 兼容：同一订单可能先做过部分退款（支付单已是 PARTIALLY_REFUNDED），
        // 此时剩余金额的全额退款仍须能执行，故 CAS 同时接受两种前态。
        // 退款额按「已退 + 本次」在 SQL 内累加：并发部分退款先提交时，读到的旧值不能覆盖其增量
        int refunded = pay == null ? 0 : paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getId, pay.getId())
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED")
                .set(Payment::getRefundNo, refundNo)
                .set(Payment::getRefundTime, now)
                .setSql("refund_amount = COALESCE(refund_amount, 0) + " + refundAmount.toPlainString()));
        if (refunded == 0) {
            // 无成功支付单（理论异常：未支付订单不应进入退款）——回退审核抢占，交还用户侧
            orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .eq(Order::getRefundStatus, "APPROVED")
                    .set(Order::getRefundStatus, "REJECTED")
                    .set(Order::getRefundAuditRemark, "未找到成功的支付单，无法退款"));
            throw new BizException("未找到该订单的成功支付记录，无法退款");
        }

        // 1.1 终态判定：合单支付单被整组共享，单个子单全额退款只让累计额增加该子单金额。
        // 只有整笔支付（整组合单）全部退完才置 REFUNDED，否则中间态 PARTIALLY_REFUNDED。
        // 以「刚写入的累计额」为 CAS 条件：并发退款期间累计额再变动时，由后一笔决定终态。
        Payment paidAfter = paymentMapper.selectById(pay.getId());
        BigDecimal totalRefunded = nz(paidAfter == null ? null : paidAfter.getRefundAmount());
        paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getId, pay.getId())
                .eq(Payment::getRefundAmount, totalRefunded)
                .set(Payment::getStatus,
                        totalRefunded.compareTo(nz(pay.getAmount())) >= 0 ? "REFUNDED" : "PARTIALLY_REFUNDED"));

        // 2. 订单置已取消（原状态可能是 PAID/SHIPPED/DELIVERED/COMPLETED，均允许退款后取消）
        String cancelReason = cancelReasonOverride != null ? cancelReasonOverride
                : "退款：" + (order.getRefundReason() == null ? "用户申请退款" : order.getRefundReason());
        orderStateMachine.markCancelledByRefund(order, cancelReason, now);

        // 3. 回补库存 + 释放秒杀/预售名额
        // R-01：只回补「剩余可退数量」——同一订单可能先做过部分退款（已按明细回过
        // 一次），不过滤已退行会导致库存多回补、销量重复回退、积分重复扣回。
        // R-04：shipTime 非空 = 货已出仓，生鲜「仅退款不退货」场景货不会回仓，
        // 若照旧回补会造成库存虚高；只有未发货（PAID 且未发货）退款才回补预占库存。
        Map<Long, Integer> refundedQty = refundedQtyByItem(order.getId());
        if (order.getShipTime() == null) {
            restoreStock(order.getId(), order.getOrderNo(), "退款回补库存", refundedQty);
        }
        participationCleaner.releaseByOrderId(order.getId());
        // 全额退款后订单已置取消，不再需要履约：释放占用的骑手运力
        riderCapacityService.release(order.getRiderId());

        // 4. 释放优惠券 + 退还抵扣积分 + 扣回支付赠送积分
        couponService.releaseByOrderNo(order.getOrderNo());
        if (order.getPointsUsed() != null && order.getPointsUsed() > 0) {
            // 增量退还：部分退款已按比例退过一部分，这里只补差额（R-01）
            memberService.refundPoints(order.getUserId(), order.getPointsUsed(),
                    order.getOrderNo(), refundNo);
        }
        // 扣回量以「原发放 - 已扣回」为上限闸门，部分退款扣过的不会重复扣（R-01）
        memberService.revokeEarnedPoints(order.getUserId(), order.getOrderNo());

        // 5. 回退销量与销售日汇总（支付确认时累加的逆向；只退剩余数量，
        //    GREATEST 兜底防止风控口径下出现负销量/负销售额，R-06）
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        for (OrderItem item : items) {
            int remain = nzInt(item.getQuantity()) - refundedQty.getOrDefault(item.getId(), 0);
            if (remain <= 0) {
                continue; // 该行已在之前的部分退款中全部退过
            }
            BigDecimal rowAmount = (item.getPrice() == null ? BigDecimal.ZERO : item.getPrice())
                    .multiply(BigDecimal.valueOf(remain));
            productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, item.getProductId())
                    .setSql("sales = GREATEST(sales - " + remain + ", 0)"));
            rollbackDailySales(item.getProductId(), remain, rowAmount, order.getPayTime());
        }

        // 5.5 P3 配套：退款单留痕置已退款、商家结算冲回、已开发票红冲
        orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                .eq(OrderRefund::getOrderNo, order.getOrderNo())
                .eq(OrderRefund::getStatus, "APPLIED")
                .set(OrderRefund::getStatus, "REFUNDED")
                .set(OrderRefund::getRefundTime, now));
        merchantFundService.reverseOnRefund(order.getMerchantId(), order.getOrderNo(), refundAmount,
                refundNo);
        cancelInvoicesOnRefund(order.getId(), "全额退款 ¥" + refundAmount.toPlainString());

        // 6. 支付宝真实退款：outRequestNo 复用本地 refundNo，网络异常/重试可幂等重放。
        //    必须先拿到渠道结果再发站内信——此前先发「退款已完成」再调网关，
        //    网关失败时用户已被告知退款成功（消息与资金状态不同步）。
        boolean gatewayConfirmed = true;
        WechatPayGatewayService.RefundResult wxFull =
                wechatRefund(pay, refundAmount, refundNo, cancelReason);
        if (wxFull != null) {
            gatewayConfirmed = wechatRefundConfirmed(wxFull, refundNo);
            if (!gatewayConfirmed) {
                log.error("微信退款失败，本地已标记退款，需人工核对 payNo={} outRefundNo={} status={}",
                        pay.getPayNo(), refundNo, wxFull.status());
                notifyAdminsRefundReview(order.getOrderNo(), refundAmount, refundNo,
                        "微信网关未受理：" + (wxFull.subMsg() == null ? wxFull.subCode() : wxFull.subMsg()));
            }
        } else if (alipayPaid != null && alipayGatewayService.enabled()) {
            AlipayGatewayService.RefundResult result = alipayGatewayService.refund(
                    alipayPaid.getPayNo(), refundAmount, refundNo, cancelReason);
            if (!result.success()) {
                gatewayConfirmed = false;
                log.error("支付宝退款失败，本地已标记退款，需人工核对 payNo={} outRequestNo={} subCode={}",
                        alipayPaid.getPayNo(), refundNo, result.subCode());
                notifyAdminsRefundReview(order.getOrderNo(), refundAmount, refundNo,
                        "网关未受理：" + (result.subMsg() == null ? result.subCode() : result.subMsg()));
            } else if (!"Y".equals(result.fundChange())) {
                // fund_change 非 Y 时必须用退款查询确认，不能推断退款成功
                AlipayGatewayService.RefundQueryResult query =
                        alipayGatewayService.refundQuery(alipayPaid.getPayNo(), refundNo);
                if (query.refundSucceeded()) {
                    log.info("支付宝退款查询确认成功 payNo={} outRequestNo={}", alipayPaid.getPayNo(), refundNo);
                } else {
                    gatewayConfirmed = false;
                    log.warn("支付宝退款受理但资金未确认变化，需人工核对 payNo={} outRequestNo={} refundStatus={}",
                            alipayPaid.getPayNo(), refundNo, query.refundStatus());
                    notifyAdminsRefundReview(order.getOrderNo(), refundAmount, refundNo,
                            "受理但资金未确认（refundStatus=" + query.refundStatus() + "）");
                }
            }
        }

        // 7. 站内信：退款结果主动触达（P2-3）。三条退款入口（用户取消 / 商家审核同意 /
        //    商家主动关单）都汇聚到这里，bizNo 以订单号幂等，重复执行不会重复通知。
        //    文案按渠道结果区分：未确认出金时只能说「处理中」，不能宣称已完成。
        if (notifyUser) {
            String amountText = refundAmount == null ? "0" : refundAmount.toPlainString();
            if (gatewayConfirmed) {
                notificationService.create(order.getUserId(), "ORDER", "退款已完成",
                        "订单 " + order.getOrderNo() + " 已退款 ¥" + amountText
                                + "，款项已原路退回支付账户。取消原因：" + cancelReason,
                        "REFUND_DONE:" + order.getOrderNo(), "/order/" + order.getOrderNo());
            } else {
                notificationService.create(order.getUserId(), "ORDER", "退款处理中",
                        "订单 " + order.getOrderNo() + " 的退款 ¥" + amountText
                                + " 已提交支付渠道处理，到账时间以渠道为准（退款单号 " + refundNo
                                + "）。取消原因：" + cancelReason,
                        "REFUND_DONE:" + order.getOrderNo(), "/order/" + order.getOrderNo());
            }
        }
    }

    /**
     * 支付宝出金未确认时通知全部管理员人工核对（与演示镜像 lib/refund.js 同一口径）：
     * 本地台账已按业务规则标记退款，但钱是否真退出去必须由人复核，不能静默。
     */
    private void notifyAdminsRefundReview(String orderNo, java.math.BigDecimal amount, String refundNo, String why) {
        try {
            for (com.fresh.entity.User admin : userMapper.selectList(
                    new LambdaQueryWrapper<com.fresh.entity.User>().eq(com.fresh.entity.User::getRole, "ADMIN"))) {
                notificationService.create(admin.getId(), "SYSTEM", "退款需人工核对",
                        String.format("订单 %s 业务侧已退款 ¥%s（退款单 %s），但支付宝未确认出金：%s。"
                                + "请到支付宝商户平台核对后手工退款。", orderNo, amount.toPlainString(), refundNo, why),
                        "REFUND_REVIEW:" + refundNo + ":" + admin.getId(), "/admin/finance");
            }
        } catch (Exception e) {
            log.warn("退款人工核对通知发送失败 orderNo={}: {}", orderNo, e.getMessage());
        }
    }

    /**
     * 告警：订单已关闭但收到了支付（H2 竞态），即使已自动退款也要留痕给管理员。
     * bizNo 按订单号幂等，重复回调不会重复通知。
     */
    private void notifyAdminsClosedPaid(String orderNo, BigDecimal amount, String refundNo, boolean refunded) {
        try {
            for (com.fresh.entity.User admin : userMapper.selectList(
                    new LambdaQueryWrapper<com.fresh.entity.User>()
                            .eq(com.fresh.entity.User::getRole, "ADMIN"))) {
                notificationService.create(admin.getId(), "SYSTEM", "已关闭订单收到支付",
                        String.format("订单 %s 已关闭但收到支付 ¥%s，系统已发起原路退款（退款单 %s，当前状态：%s）。"
                                        + "请关注资金是否到账。",
                                orderNo, amount.toPlainString(), refundNo, refunded ? "已退款" : "退款中/待人工核对"),
                        "CLOSED_PAID_ALERT:" + orderNo + ":" + admin.getId(), "/admin/finance");
            }
        } catch (Exception e) {
            log.warn("已关闭订单支付告警发送失败 orderNo={}: {}", orderNo, e.getMessage());
        }
    }

    /** 生成退款单号：R + 时间戳 + 8 位随机大写（申请退款与用户取消未发货共用） */
    @org.springframework.transaction.annotation.Transactional
    public String compensate(Long userId, String orderNo, String reason, BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("赔付金额必须大于 0");
        }
        Order order = getOwned(userId, orderNo);
        // 订单行锁：同一订单的并发补偿/退款串行化，下面的累计封顶才有意义
        order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getId, order.getId()).last("FOR UPDATE"));
        BigDecimal remaining = compensableRemaining(order);
        if (remaining.signum() <= 0) {
            throw new BizException("该订单累计退款/补偿已达实付金额，无法继续赔付");
        }
        if (amount.compareTo(remaining) > 0) {
            throw new BizException("赔付金额超过订单剩余可赔额度 ¥"
                    + remaining.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
        }
        // 取原支付单渠道作为回款渠道（MOCK 下仅作记录），无则回退 MOCK
        // 合单子单同样按 group_no 兜底，非首子单也能沿用真实渠道
        Payment src = locateRefundPayment(order, true);
        String channel = src == null ? "MOCK" : (src.getChannel() == null ? "MOCK" : src.getChannel());
        String refundNo = genRefundNo();
        Payment comp = new Payment();
        // 纯毫秒时间戳并发同毫秒会撞 uk_pay_no，补 4 位随机后缀
        comp.setPayNo("COMP" + System.currentTimeMillis() % 10000000000L
                + UUID.randomUUID().toString().replace("-", "").substring(0, 4).toUpperCase());
        comp.setOrderId(order.getId());
        comp.setChannel(channel);
        comp.setAmount(amount);
        comp.setStatus("REFUNDED");
        boolean realAlipay = src != null && "ALIPAY".equals(channel) && alipayGatewayService.enabled();
        boolean realWechat = src != null && isRealWechatPayment(src);
        comp.setMock(realAlipay || realWechat ? 0 : 1);
        comp.setRefundNo(refundNo);
        comp.setRefundAmount(amount);
        comp.setRefundTime(LocalDateTime.now());
        comp.setCreatedAt(LocalDateTime.now());
        paymentMapper.insert(comp);
        // 真实支付宝赔付：此前只插一条本地 REFUNDED 流水、从不调网关，用户却被通知
        // 「已原路退回」——真实支付场景属于「说赔了、钱没退」。outRequestNo 复用赔付单号，可幂等重放。
        if (realAlipay) {
            AlipayGatewayService.RefundResult result = alipayGatewayService.refund(
                    src.getPayNo(), amount, refundNo, reason);
            boolean confirmed = true;
            if (!result.success()) {
                confirmed = false;
                log.error("支付宝赔付失败，本地已记账，需人工核对 payNo={} outRequestNo={} subCode={}",
                        src.getPayNo(), refundNo, result.subCode());
                notifyAdminsRefundReview(order.getOrderNo(), amount, refundNo,
                        "网关未受理：" + (result.subMsg() == null ? result.subCode() : result.subMsg()));
            } else if (!"Y".equals(result.fundChange())) {
                AlipayGatewayService.RefundQueryResult query =
                        alipayGatewayService.refundQuery(src.getPayNo(), refundNo);
                if (!query.refundSucceeded()) {
                    confirmed = false;
                    log.warn("支付宝赔付受理但资金未确认变化，需人工核对 payNo={} outRequestNo={} refundStatus={}",
                            src.getPayNo(), refundNo, query.refundStatus());
                    notifyAdminsRefundReview(order.getOrderNo(), amount, refundNo,
                            "受理但资金未确认（refundStatus=" + query.refundStatus() + "）");
                }
            }
            if (!confirmed) {
                // 渠道未确认出金：本地流水保持「退款中」，等人工核对后再落 REFUNDED
                paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                        .eq(Payment::getId, comp.getId())
                        .set(Payment::getStatus, "REFUNDING"));
            }
        } else if (realWechat) {
            WechatPayGatewayService.RefundResult result =
                    wechatPayGatewayService.refund(src.getPayNo(), src.getAmount(), amount, refundNo, reason);
            boolean confirmed = wechatRefundConfirmed(result, refundNo);
            if (!confirmed) {
                log.error("微信赔付失败，本地已记账，需人工核对 payNo={} outRefundNo={} status={}",
                        src.getPayNo(), refundNo, result.status());
                notifyAdminsRefundReview(order.getOrderNo(), amount, refundNo,
                        "微信网关未受理：" + (result.subMsg() == null ? result.subCode() : result.subMsg()));
                paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                        .eq(Payment::getId, comp.getId())
                        .set(Payment::getStatus, "REFUNDING"));
            }
        }
        // 赔付改变净支付额：待开/已开的发票金额随之失真，作废后按新净额重开（T14）
        cancelInvoicesOnRefund(order.getId(), "赔付 ¥" + amount.toPlainString());
        // 赔付由商家承担：已结算订单要同步扣减商家结算；未结算订单由 settleOrder
        // 在结算时按「实付 - 部分退款 - 赔付」扣减，这里调用对未结算订单是幂等空操作。
        merchantFundService.reverseOnCompensation(order.getMerchantId(), order.getOrderNo(),
                amount, comp.getPayNo());
        // 注意：不修改订单状态/不回补库存/不释放券与积分——这是「商品还在、只赔瑕疵部分」的精准补偿，
        // 与 executeRefundCore 整单退款路径严格区分，避免把正常订单误取消。
        return refundNo;
    }

    public BigDecimal compensableRemaining(Long orderId) {
        Order order = orderMapper.selectById(orderId);
        return order == null ? BigDecimal.ZERO : compensableRemaining(order);
    }

    /**
     * 定位订单对应的可退款支付单。
     * 跨店合单的支付单只挂在首子单的 order_id 上，其余子单必须按 group_no 命中；
     * 非合单订单（groupNo 为空或等于自身订单号）仍按 order_id 查询，行为不变。
     */
    /** 真实微信退款：非微信渠道 / mock 单 / 未配置渠道时返回 null（表示无需真实出金） */
    private WechatPayGatewayService.RefundResult wechatRefund(Payment pay, BigDecimal amount,
                                                              String refundNo, String reason) {
        if (!isRealWechatPayment(pay)) {
            return null;
        }
        return wechatPayGatewayService.refund(pay.getPayNo(), pay.getAmount(), amount, refundNo, reason);
    }

    /** 微信退款确认：SUCCESS 直接确认；PROCESSING 必须再查一次，不能推断成功 */
    private boolean wechatRefundConfirmed(WechatPayGatewayService.RefundResult result, String refundNo) {
        if (result == null) {
            return true;
        }
        if (result.success() && "SUCCESS".equals(result.status())) {
            return true;
        }
        if (result.success() && "PROCESSING".equals(result.status())) {
            return wechatPayGatewayService.refundQuery(refundNo).refundSucceeded();
        }
        return false;
    }

    /** 真实微信支付单（mock=0 且渠道为 WECHAT/WECHAT_H5 且网关已配置） */
    private boolean isRealWechatPayment(Payment pay) {
        if (pay == null || Integer.valueOf(1).equals(pay.getMock())
                || !wechatPayGatewayService.enabled()) {
            return false;
        }
        return "WECHAT".equals(pay.getChannel()) || "WECHAT_H5".equals(pay.getChannel());
    }

    private Payment locateRefundPayment(Order order) {
        return locateRefundPayment(order, false);
    }

    /**
     * @param includeRefunded true 表示同时接受已退款完的支付单（仅用于取回款渠道等只读场景）
     */
    private Payment locateRefundPayment(Order order, boolean includeRefunded) {
        String groupNo = order.getGroupNo();
        if (groupNo != null && !groupNo.isBlank() && !groupNo.equals(order.getOrderNo())) {
            Payment p = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                    .eq(Payment::getGroupNo, groupNo)
                    .in(Payment::getStatus, includeRefunded
                            ? List.of("SUCCESS", "PARTIALLY_REFUNDED", "REFUNDED")
                            : List.of("SUCCESS", "PARTIALLY_REFUNDED"))
                    .last("limit 1"));
            if (p != null) {
                return p;
            }
        }
        return paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .in(Payment::getStatus, includeRefunded
                        ? List.of("SUCCESS", "PARTIALLY_REFUNDED", "REFUNDED")
                        : List.of("SUCCESS", "PARTIALLY_REFUNDED"))
                .last("limit 1"));
    }

    /** 是否为跨店合单子单（单店订单 groupNo 为空或等于自身订单号） */
    private boolean isGroupChild(Order order) {
        String groupNo = order.getGroupNo();
        return groupNo != null && !groupNo.isBlank() && !groupNo.equals(order.getOrderNo());
    }

    /**
     * 单订单累计出金（退款 + 赔付）——全站净销售额/日出金统计的唯一口径入口。
     *
     * <p>非合单：Σ payment.refund_amount（含 COMP 赔付行，排除 DUP 冲销行）。
     * 合单子单：组支付单被整组共享，不能按流水汇总，取「本单部分退款 + 本单整单退款 + 本单 COMP 赔付」。</p>
     */
    public BigDecimal outflowOf(Long orderId) {
        Order order = orderMapper.selectById(orderId);
        return order == null ? BigDecimal.ZERO : outflowOf(order);
    }

    public BigDecimal outflowOf(Order order) {
        if (order == null || order.getId() == null) {
            return BigDecimal.ZERO;
        }
        return outflowOf(order, paymentsOf(order.getId()));
    }

    /** 批量口径：报表一次取完流水后内存分组，公式与单笔完全一致，避免逐单查询。 */
    public Map<Long, BigDecimal> outflowByOrderId(Collection<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> ids = orders.stream().map(Order::getId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, List<Payment>> byOrder = paymentMapper.selectList(
                        new LambdaQueryWrapper<Payment>().in(Payment::getOrderId, ids))
                .stream().collect(Collectors.groupingBy(Payment::getOrderId));
        Map<Long, BigDecimal> result = new HashMap<>();
        for (Order order : orders) {
            if (order.getId() != null) {
                result.put(order.getId(),
                        outflowOf(order, byOrder.getOrDefault(order.getId(), Collections.emptyList())));
            }
        }
        return result;
    }

    /** 单订单累计赔付（COMP 行，排除 DUP）：展示/审计用，不含普通退款。 */
    public BigDecimal compensationOf(Order order) {
        if (order == null || order.getId() == null) {
            return BigDecimal.ZERO;
        }
        return paymentsOf(order.getId()).stream()
                .filter(this::isCompensation)
                .filter(p -> !isDuplicateRefund(p))
                .map(p -> nz(p.getRefundAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private List<Payment> paymentsOf(Long orderId) {
        return paymentMapper.selectList(new LambdaQueryWrapper<Payment>().eq(Payment::getOrderId, orderId));
    }

    private BigDecimal outflowOf(Order order, List<Payment> payments) {
        if (isGroupChild(order)) {
            BigDecimal refunded = nz(order.getPartialRefundAmount());
            if ("REFUNDED".equals(order.getRefundStatus())) {
                refunded = refunded.add(nz(order.getRefundAmount()));
            }
            return refunded.add(payments.stream()
                    .filter(this::isCompensation)
                    .filter(p -> !isDuplicateRefund(p))
                    .map(p -> nz(p.getRefundAmount()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
        }
        return payments.stream()
                .filter(p -> !isDuplicateRefund(p))
                .map(p -> nz(p.getRefundAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private boolean isCompensation(Payment payment) {
        String no = payment.getPayNo();
        return no != null && no.startsWith("COMP");
    }

    /**
     * 实付 - 已退款/已补偿累计；所有赔付出口（售后、平台介入、SLA 超时赔）共用的硬天花板。
     */
    private BigDecimal compensableRemaining(Order order) {
        return nz(order.getPayAmount()).subtract(outflowOf(order)).max(BigDecimal.ZERO);
    }

    /**
     * 重复支付的自动退款（退款单号 "DUP"+payNo）是本笔多扣钱的冲销，不属于本单退款。
     * 计入可退/可开票额度会让仍然有效的订单（PAID）被误判为「已退满」，
     * 开票时直接报「无可开票金额」。判定按退款单号前缀，不依赖支付单状态。
     */
    private boolean isDuplicateRefund(Payment payment) {
        String no = payment.getRefundNo();
        return no != null && no.startsWith("DUP");
    }

    private String genRefundNo() {
        return "R" + new java.text.SimpleDateFormat("yyyyMMddHHmmss").format(new java.util.Date())
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 8).toUpperCase();
    }

    private Order getOwned(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("订单不存在");
        }
        return order;
    }
}
