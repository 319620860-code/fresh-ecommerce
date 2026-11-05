package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.common.PaymentEventPublisher;
import com.fresh.dto.PaymentVO;
import com.fresh.entity.Order;
import com.fresh.entity.OrderGroup;
import com.fresh.entity.Payment;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.service.AlipayGatewayService;
import com.fresh.service.OrderService;
import com.fresh.service.PaymentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class PaymentServiceImpl implements PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentServiceImpl.class);

    @Autowired
    private PaymentMapper paymentMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderService orderService;
    @Autowired
    private PaymentEventPublisher paymentEventPublisher;
    @Autowired
    private AlipayGatewayService alipayGatewayService;
    @Autowired
    private com.fresh.mapper.OrderGroupMapper orderGroupMapper;

    /** 单轮对账最多核实的支付单数：控制外部渠道调用与单轮耗时，剩余留待下一轮 */
    @Value("${payment.reconcile.batch-limit:50}")
    private int reconcileBatchLimit;

    @Override
    @Transactional
    public PaymentVO create(Long userId, Long orderId) {
        return create(userId, orderId, null);
    }

    @Override
    @Transactional
    public PaymentVO create(Long userId, Long orderId, String channel) {
        Order order = orderMapper.selectById(orderId);
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("订单不存在");
        }
        if (!"CREATED".equals(order.getStatus())) {
            throw new BizException("订单当前状态不可支付");
        }
        // 未显式指定渠道时落到演示渠道：缺省绝不能是支付宝，否则漏参的调用方会直接建出真实扣款单
        String want = channel == null || channel.isBlank()
                ? "WECHAT" : channel.trim().toUpperCase(java.util.Locale.ROOT);
        boolean wantAlipay = "ALIPAY".equals(want);
        boolean wantDemo = "WECHAT".equals(want) || "UNIONPAY".equals(want);
        if (!wantAlipay && !wantDemo) {
            throw new BizException("不支持的支付方式（可选：支付宝 / 微信（演示）/ 云闪付（演示））");
        }
        if (wantAlipay && !alipayGatewayService.enabled()) {
            throw new BizException("支付宝支付尚未开通，请选择微信/云闪付演示通道或联系管理员配置");
        }

        // 复用同渠道待支付单；切换演示渠道可作废旧模拟单。
        // 若旧单是支付宝，绝不能在未关单的情况下切走，否则用户可能在旧收银台付款造成重复扣款。
        Payment exist = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, orderId)
                .eq(Payment::getStatus, "PENDING")
                .last("limit 1"));
        if (exist != null) {
            String existing = exist.getChannel();
            if (want.equals(existing)) {
                PaymentVO vo = PaymentConfirmProcessor.toVO(exist, order.getOrderNo());
                if (wantAlipay) {
                    // 复用待支付单时重新取扫码链接：当面付短链优先，未签约当面付降级 page.pay 网关链接；
                    // paymentHtml 一并补齐，保证「浏览器打开付款页」兜底按钮重开弹窗后仍可用
                    String subject = "鲜达生鲜订单 " + order.getOrderNo();
                    String qr = alipayGatewayService.precreate(exist.getPayNo(), exist.getAmount(), subject);
                    vo.setCodeUrl(qr.isBlank()
                            ? alipayGatewayService.pagePayUrl(exist.getPayNo(), exist.getAmount(), subject)
                            : qr);
                    vo.setPaymentHtml(alipayGatewayService.pagePay(exist.getPayNo(), exist.getAmount(), subject));
                }
                return vo;
            }
            if ("ALIPAY".equals(existing) && alipayGatewayService.enabled()) {
                // 切走前必须确保旧支付宝单不再可付，否则用户可能在旧收银台付款造成重复扣款：
                // 已支付 → 按成功入账并拒绝切换；未支付 → 调 alipay.trade.close 关单
                // （或交易从未创建 / 已关闭）后才作废旧单放行切换。
                // 通道事后被关闭时不做远端操作，按旧口径直接作废本地单（与管理端停用行为一致）。
                AlipayGatewayService.QueryResult q = alipayGatewayService.query(exist.getPayNo());
                if (q.paid()) {
                    paymentEventPublisher.publishConfirmed(userId, exist.getPayNo());
                    throw new BizException("该支付宝订单已完成支付，请刷新订单状态");
                }
                boolean closed = alipayGatewayService.close(exist.getPayNo());
                boolean safeVoid = closed
                        || "ACQ.TRADE_NOT_EXIST".equals(q.subCode())
                        || "TRADE_CLOSED".equals(q.tradeStatus());
                if (!safeVoid) {
                    throw new BizException("支付宝订单暂时无法关闭（可能正在支付中），请完成支付或稍后再试");
                }
            }
            paymentMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Payment>()
                    .eq(Payment::getId, exist.getId())
                    .eq(Payment::getStatus, "PENDING")
                    .set(Payment::getStatus, "FAILED"));
        }

        Payment payment = new Payment();
        payment.setPayNo(PaymentConfirmProcessor.generatePayNo());
        payment.setOrderId(order.getId());
        payment.setUserId(userId);
        payment.setAmount(order.getPayAmount());
        payment.setStatus("PENDING");
        if (wantAlipay) {
            payment.setChannel("ALIPAY");
            payment.setMock(0);
            paymentMapper.insert(payment);
            String subject = "鲜达生鲜订单 " + order.getOrderNo();
            String html = alipayGatewayService.pagePay(payment.getPayNo(), payment.getAmount(), subject);
            PaymentVO vo = PaymentConfirmProcessor.toVO(payment, order.getOrderNo());
            vo.setPaymentHtml(html);
            // 扫码付款：当面付官方短链优先（qr.alipay.com/...，二维码稀疏易扫）；
            // 应用未签约当面付时降级为 page.pay GET 网关链接（链接长，二维码稠密但同样可扫）。
            String qr = alipayGatewayService.precreate(payment.getPayNo(), payment.getAmount(), subject);
            if (!qr.isBlank()) {
                vo.setCodeUrl(qr);
            } else {
                vo.setCodeUrl(alipayGatewayService.pagePayUrl(payment.getPayNo(), payment.getAmount(), subject));
            }
            return vo;
        }

        payment.setChannel(want);
        payment.setMock(1);
        payment.setCodeUrl("mockpay://pay/" + payment.getPayNo() + "?channel=" + want);
        paymentMapper.insert(payment);
        return PaymentConfirmProcessor.toVO(payment, order.getOrderNo());
    }

    @Override
    @Transactional
    public PaymentVO createForGroup(Long userId, String groupNo, String channel) {
        OrderGroup group = orderGroupMapper.selectOne(new LambdaQueryWrapper<OrderGroup>()
                .eq(OrderGroup::getGroupNo, groupNo).last("limit 1"));
        if (group == null || !group.getUserId().equals(userId)) {
            throw new BizException("账单不存在");
        }
        if (!OrderGroup.STATUS_CREATED.equals(group.getStatus())) {
            throw new BizException("该账单当前状态不可支付");
        }
        // 组内子单必须全部仍待支付：任一张已取消/已支付，都不能再对整组发起收款
        List<Order> children = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getGroupNo, groupNo));
        if (children.isEmpty()) {
            throw new BizException("账单内没有可支付的订单");
        }
        for (Order child : children) {
            if (!"CREATED".equals(child.getStatus())) {
                throw new BizException("账单内订单 " + child.getOrderNo() + " 当前状态不可支付");
            }
        }

        String want = channel == null || channel.isBlank()
                ? "WECHAT" : channel.trim().toUpperCase(java.util.Locale.ROOT);
        boolean wantAlipay = "ALIPAY".equals(want);
        boolean wantDemo = "WECHAT".equals(want) || "UNIONPAY".equals(want);
        if (!wantAlipay && !wantDemo) {
            throw new BizException("不支持的支付方式（可选：支付宝 / 微信（演示）/ 云闪付（演示））");
        }
        if (wantAlipay && !alipayGatewayService.enabled()) {
            throw new BizException("支付宝支付尚未开通，请选择微信/云闪付演示通道或联系管理员配置");
        }

        // 复用同渠道的组支付单；切换渠道时与单订单口径一致，先确保旧支付宝单不可再付
        Payment exist = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getGroupNo, groupNo)
                .eq(Payment::getStatus, "PENDING")
                .last("limit 1"));
        if (exist != null) {
            String existing = exist.getChannel();
            if (want.equals(existing)) {
                PaymentVO vo = PaymentConfirmProcessor.toVO(exist, groupNo);
                if (wantAlipay) {
                    String subject = "鲜达生鲜合单 " + groupNo;
                    String qr = alipayGatewayService.precreate(exist.getPayNo(), exist.getAmount(), subject);
                    vo.setCodeUrl(qr.isBlank()
                            ? alipayGatewayService.pagePayUrl(exist.getPayNo(), exist.getAmount(), subject)
                            : qr);
                    vo.setPaymentHtml(alipayGatewayService.pagePay(exist.getPayNo(), exist.getAmount(), subject));
                }
                return vo;
            }
            if ("ALIPAY".equals(existing) && alipayGatewayService.enabled()) {
                AlipayGatewayService.QueryResult q = alipayGatewayService.query(exist.getPayNo());
                if (q.paid()) {
                    paymentEventPublisher.publishConfirmed(userId, exist.getPayNo());
                    throw new BizException("该账单已完成支付，请刷新账单状态");
                }
                boolean closed = alipayGatewayService.close(exist.getPayNo());
                boolean safeVoid = closed
                        || "ACQ.TRADE_NOT_EXIST".equals(q.subCode())
                        || "TRADE_CLOSED".equals(q.tradeStatus());
                if (!safeVoid) {
                    throw new BizException("支付宝账单暂时无法关闭（可能正在支付中），请完成支付或稍后再试");
                }
            }
            paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                    .eq(Payment::getId, exist.getId())
                    .eq(Payment::getStatus, "PENDING")
                    .set(Payment::getStatus, "FAILED"));
        }

        Payment payment = new Payment();
        // 组支付的 out_trade_no 即组号：渠道侧一笔交易天然覆盖整组，回调/查单/退款都以组号对齐
        payment.setPayNo(groupNo);
        payment.setGroupNo(groupNo);
        payment.setOrderId(children.get(0).getId());
        payment.setUserId(userId);
        payment.setAmount(group.getPayAmount());
        payment.setStatus("PENDING");
        String subject = "鲜达生鲜合单 " + groupNo;
        if (wantAlipay) {
            payment.setChannel("ALIPAY");
            payment.setMock(0);
            paymentMapper.insert(payment);
            String html = alipayGatewayService.pagePay(payment.getPayNo(), payment.getAmount(), subject);
            PaymentVO vo = PaymentConfirmProcessor.toVO(payment, groupNo);
            vo.setPaymentHtml(html);
            String qr = alipayGatewayService.precreate(payment.getPayNo(), payment.getAmount(), subject);
            vo.setCodeUrl(qr.isBlank()
                    ? alipayGatewayService.pagePayUrl(payment.getPayNo(), payment.getAmount(), subject)
                    : qr);
            return vo;
        }
        payment.setChannel(want);
        payment.setMock(1);
        payment.setCodeUrl("mockpay://pay/" + payment.getPayNo() + "?channel=" + want);
        paymentMapper.insert(payment);
        return PaymentConfirmProcessor.toVO(payment, groupNo);
    }

    @Override
    public PaymentVO confirmMock(Long userId, String payNo) {
        Payment payment = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, payNo).last("limit 1"));
        if (payment != null && "ALIPAY".equals(payment.getChannel())) {
            throw new BizException("支付宝订单请完成支付宝收银台支付，平台将按异步通知/查询结果确认");
        }
        // 路由到支付事件发布器：默认本地同步处理（行为与改造前一致）；
        // 若 payment.mq.enabled=true，则由 RocketMQ 消费者异步以消费幂等方式处理。
        paymentEventPublisher.publishConfirmed(userId, payNo);
        // 本地模式：发布器已同步完成，此处查到即为 SUCCESS；
        // MQ 模式：返回受理态，由消费端异步置成功（客户端轮询状态即可）。
        return getByPayNo(userId, payNo);
    }

    @Override
    public PaymentVO getByPayNo(Long userId, String payNo) {
        Payment payment = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, payNo).last("limit 1"));
        if (payment == null) {
            throw new BizException("支付单不存在");
        }
        Order order = orderMapper.selectById(payment.getOrderId());
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("支付单不存在");
        }
        // 支付宝待支付单：主动查询补偿（异步通知尚未到达/本地无公网 notify_url 时）
        if ("ALIPAY".equals(payment.getChannel()) && "PENDING".equals(payment.getStatus())
                && alipayGatewayService.enabled()) {
            AlipayGatewayService.QueryResult query = alipayGatewayService.query(payment.getPayNo());
            if (query.paid()) {
                paymentMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Payment>()
                        .eq(Payment::getId, payment.getId())
                        .eq(Payment::getStatus, "PENDING")
                        .set(Payment::getTransactionId,
                                StringUtils.hasText(query.tradeNo()) ? query.tradeNo() : payment.getTransactionId()));
                try {
                    paymentEventPublisher.publishConfirmed(userId, payment.getPayNo());
                } catch (BizException e) {
                    log.warn("支付宝查询已支付但本地确认失败 payNo={}: {}", payment.getPayNo(), e.getMessage());
                }
                payment = paymentMapper.selectById(payment.getId());
            }
        }
        return PaymentConfirmProcessor.toVO(payment,
                payment.getGroupNo() != null ? payment.getGroupNo() : order.getOrderNo());
    }

    @Override
    public Map<String, Object> reconcilePendingAlipay() {
        Map<String, Object> out = new LinkedHashMap<>();
        boolean enabled = alipayGatewayService.enabled();
        out.put("enabled", enabled);
        int checked = 0;
        int settled = 0;
        if (!enabled) {
            out.put("checked", 0);
            out.put("settled", 0);
            return out;
        }
        // 近 24h 的 FAILED 也纳入：取消时会把支付单置失败，若关单失败而用户仍完成付款，
        // 只能靠渠道查询发现这笔钱，再由确认处理器按订单状态补确认或原路退款。
        LocalDateTime since = LocalDateTime.now().minusHours(24);
        int limit = Math.max(1, Math.min(reconcileBatchLimit, 200));
        List<Payment> pendings = paymentMapper.selectList(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getChannel, "ALIPAY")
                .in(Payment::getStatus, "PENDING", "FAILED")
                .ge(Payment::getCreatedAt, since)
                .orderByAsc(Payment::getCreatedAt)
                .orderByAsc(Payment::getId)
                .last("limit " + limit));
        for (Payment p : pendings) {
            Order order = orderMapper.selectById(p.getOrderId());
            if (order == null) {
                continue;
            }
            String bizNo = p.getGroupNo() != null ? p.getGroupNo() : order.getOrderNo();
            if (p.getGroupNo() != null && !p.getGroupNo().isBlank()) {
                OrderGroup group = orderGroupMapper.selectOne(new LambdaQueryWrapper<OrderGroup>()
                        .eq(OrderGroup::getGroupNo, p.getGroupNo()).last("limit 1"));
                if (group == null) {
                    continue;
                }
                // 已入账的组不再重复处理；已关闭（整组回滚）的组仍要查——钱可能已到账，需要整组退款
                if ("PENDING".equals(p.getStatus()) && OrderGroup.STATUS_PAID.equals(group.getStatus())) {
                    continue;
                }
            } else if ("PENDING".equals(p.getStatus()) && !"CREATED".equals(order.getStatus())) {
                // PENDING 维持旧口径（只处理待支付订单）；FAILED 必须交给渠道核实后分流
                continue;
            }
            checked++;
            AlipayGatewayService.QueryResult query = alipayGatewayService.query(p.getPayNo());
            if (!query.paid()) {
                continue;
            }
            paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                    .eq(Payment::getId, p.getId())
                    .in(Payment::getStatus, "PENDING", "FAILED")
                    .set(Payment::getTransactionId,
                            StringUtils.hasText(query.tradeNo()) ? query.tradeNo() : p.getTransactionId()));
            try {
                paymentEventPublisher.publishConfirmed(order.getUserId(), p.getPayNo());
                settled++;
                log.info("支付对账入账成功 payNo={} bizNo={} tradeNo={}", p.getPayNo(), bizNo, query.tradeNo());
            } catch (BizException e) {
                log.error("支付对账查询已支付但本地确认失败 payNo={}: {}", p.getPayNo(), e.getMessage());
            }
        }
        out.put("checked", checked);
        out.put("settled", settled);
        return out;
    }
}
