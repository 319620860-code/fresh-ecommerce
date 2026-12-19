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
import com.fresh.service.WechatPayGatewayService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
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
    private WechatPayGatewayService wechatPayGatewayService;
    @Autowired
    private com.fresh.mapper.OrderGroupMapper orderGroupMapper;
    /** 业务指标埋点（/actuator/prometheus）：支付发起 / 支付确认 */
    @Autowired
    private com.fresh.config.BusinessMetrics businessMetrics;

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
        return create(userId, orderId, channel, null);
    }

    @Override
    @Transactional
    public PaymentVO create(Long userId, Long orderId, String channel, String clientIp) {
        Order order = orderMapper.selectById(orderId);
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("订单不存在");
        }
        if (!"CREATED".equals(order.getStatus())) {
            throw new BizException("订单当前状态不可支付");
        }
        // 未显式指定渠道时落到微信：微信未配置时自动 mock，不会建出真实扣款单
        String want = channel == null || channel.isBlank()
                ? "WECHAT" : channel.trim().toUpperCase(java.util.Locale.ROOT);
        boolean wantAlipay = "ALIPAY".equals(want);
        boolean wantWechat = "WECHAT".equals(want);
        boolean wantWechatH5 = "WECHAT_H5".equals(want);
        if (!wantAlipay && !wantWechat && !wantWechatH5 && !"UNIONPAY".equals(want)) {
            throw new BizException("不支持的支付方式（可选：支付宝 / 微信扫码 / 微信H5 / 云闪付）");
        }
        if (wantAlipay && !alipayGatewayService.enabled()) {
            throw new BizException("支付宝支付尚未开通，请选择微信/云闪付通道或联系管理员配置");
        }
        // 微信凭证齐全才走真实 APIv3；否则自动进入 mock 模式（假二维码，不发真实请求）
        boolean realWechat = (wantWechat || wantWechatH5) && wechatPayGatewayService.enabled();

        // 复用同渠道待支付单；切换演示渠道可作废旧模拟单。
        // 若旧单是支付宝，绝不能在未关单的情况下切走，否则用户可能在旧收银台付款造成重复扣款。
        Payment exist = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, orderId)
                .eq(Payment::getStatus, "PENDING")
                .last("limit 1"));
        if (exist != null) {
            String existing = exist.getChannel();
            // 已切换真实微信后，不复用历史 mock 单（否则商家配置好了用户仍看到假二维码）
            if (want.equals(existing) && !(realWechat && Integer.valueOf(1).equals(exist.getMock()))) {
                PaymentVO vo = PaymentConfirmProcessor.toVO(exist, order.getOrderNo());
                if (wantAlipay) {
                    // 复用待支付单时重新取扫码链接：当面付短链优先，未签约当面付降级 page.pay 网关链接；
                    // paymentHtml 一并补齐，保证「浏览器打开付款页」兜底按钮重开弹窗后仍可用。
                    // 链接必须落库，否则用户关闭弹窗后再查询支付单拿到 code_url=NULL，按钮点击无反应。
                    String subject = "鲜达生鲜订单 " + order.getOrderNo();
                    String qr = alipayGatewayService.precreate(exist.getPayNo(), exist.getAmount(), subject);
                    String codeUrl = qr.isBlank()
                            ? alipayGatewayService.pagePayUrl(exist.getPayNo(), exist.getAmount(), subject)
                            : qr;
                    vo.setCodeUrl(codeUrl);
                    vo.setPaymentHtml(alipayGatewayService.pagePay(exist.getPayNo(), exist.getAmount(), subject));
                    paymentMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Payment>()
                            .eq(Payment::getId, exist.getId())
                            .set(Payment::getCodeUrl, codeUrl));
                } else if (realWechat && !Integer.valueOf(1).equals(exist.getMock())) {
                    // 复用待支付单时重新取微信支付链接（code_url 有效期 2 小时，过期后需重新下单）
                    String url = realWechatPayUrl(exist.getPayNo(), exist.getAmount(),
                            order.getOrderNo(), wantWechatH5, clientIp);
                    applyWechatUrl(vo, url, wantWechatH5);
                    paymentMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Payment>()
                            .eq(Payment::getId, exist.getId())
                            .set(Payment::getCodeUrl, url));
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
            } else if (isWechatChannel(existing) && wechatPayGatewayService.enabled()
                    && !Integer.valueOf(1).equals(exist.getMock())) {
                // 切走前必须确保旧微信支付单不可再付，否则用户可能在旧二维码继续付款造成重复扣款
                WechatPayGatewayService.QueryResult q = wechatPayGatewayService.query(exist.getPayNo());
                if (q.paid()) {
                    paymentEventPublisher.publishConfirmed(userId, exist.getPayNo());
                    throw new BizException("该微信支付订单已完成支付，请刷新订单状态");
                }
                boolean closed = wechatPayGatewayService.close(exist.getPayNo());
                boolean safeVoid = closed
                        || "ORDER_NOT_EXIST".equals(q.subCode())
                        || "ORDER_CLOSED".equals(q.tradeState());
                if (!safeVoid) {
                    throw new BizException("微信支付订单暂时无法关闭（可能正在支付中），请完成支付或稍后再试");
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
            String subject = "鲜达生鲜订单 " + order.getOrderNo();
            String html = alipayGatewayService.pagePay(payment.getPayNo(), payment.getAmount(), subject);
            // 扫码付款：当面付官方短链优先（qr.alipay.com/...，二维码稀疏易扫）；
            // 应用未签约当面付时降级为 page.pay GET 网关链接（链接长，二维码稠密但同样可扫）。
            // 关键：code_url 必须先于入库写入。旧实现在 insert 之后只设置到返回对象，未落库，
            // 用户关闭支付弹窗后再次查询支付单会拿到 code_url=NULL，前端「在浏览器打开」按钮点击无反应。
            String codeUrl = alipayGatewayService.precreate(payment.getPayNo(), payment.getAmount(), subject);
            if (codeUrl.isBlank()) {
                codeUrl = alipayGatewayService.pagePayUrl(payment.getPayNo(), payment.getAmount(), subject);
            }
            payment.setCodeUrl(codeUrl);
            insertPayment(payment);
            PaymentVO vo = PaymentConfirmProcessor.toVO(payment, order.getOrderNo());
            vo.setPaymentHtml(html);
            vo.setCodeUrl(codeUrl);
            return vo;
        }

        if (realWechat) {
            payment.setChannel(want);
            payment.setMock(0);
            String url = realWechatPayUrl(payment.getPayNo(), payment.getAmount(),
                    order.getOrderNo(), wantWechatH5, clientIp);
            payment.setCodeUrl(url);
            insertPayment(payment);
            PaymentVO vo = PaymentConfirmProcessor.toVO(payment, order.getOrderNo());
            applyWechatUrl(vo, url, wantWechatH5);
            return vo;
        }

        payment.setChannel(want);
        payment.setMock(1);
        if (wantWechat || wantWechatH5) {
            // 微信未配置：返回可辨识的假二维码（mockwechat://），日志已由网关标注 [mock]
            Map<String, Object> mockParams = wechatPayGatewayService.mockPrepay(
                    payment.getPayNo(), payment.getAmount(), wantWechatH5);
            String mockCodeUrl = String.valueOf(mockParams.get("codeUrl"));
            payment.setCodeUrl(mockCodeUrl);
            insertPayment(payment);
            PaymentVO vo = PaymentConfirmProcessor.toVO(payment, order.getOrderNo());
            vo.setCodeUrl(mockCodeUrl);
            vo.setMock(1);
            return vo;
        }
        payment.setCodeUrl("mockpay://pay/" + payment.getPayNo() + "?channel=" + want);
        insertPayment(payment);
        return PaymentConfirmProcessor.toVO(payment, order.getOrderNo());
    }

    @Override
    @Transactional
    public PaymentVO createForGroup(Long userId, String groupNo, String channel) {
        return createForGroup(userId, groupNo, channel, null);
    }

    @Override
    @Transactional
    public PaymentVO createForGroup(Long userId, String groupNo, String channel, String clientIp) {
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
        boolean wantWechat = "WECHAT".equals(want);
        boolean wantWechatH5 = "WECHAT_H5".equals(want);
        if (!wantAlipay && !wantWechat && !wantWechatH5 && !"UNIONPAY".equals(want)) {
            throw new BizException("不支持的支付方式（可选：支付宝 / 微信扫码 / 微信H5 / 云闪付）");
        }
        if (wantAlipay && !alipayGatewayService.enabled()) {
            throw new BizException("支付宝支付尚未开通，请选择微信/云闪付通道或联系管理员配置");
        }
        boolean realWechat = (wantWechat || wantWechatH5) && wechatPayGatewayService.enabled();

        // 复用同渠道的组支付单；切换渠道时与单订单口径一致，先确保旧支付宝单不可再付
        Payment exist = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getGroupNo, groupNo)
                .eq(Payment::getStatus, "PENDING")
                .last("limit 1"));
        if (exist != null) {
            String existing = exist.getChannel();
            if (want.equals(existing) && !(realWechat && Integer.valueOf(1).equals(exist.getMock()))) {
                PaymentVO vo = PaymentConfirmProcessor.toVO(exist, groupNo);
                if (wantAlipay) {
                    String subject = "鲜达生鲜合单 " + groupNo;
                    String qr = alipayGatewayService.precreate(exist.getPayNo(), exist.getAmount(), subject);
                    String codeUrl = qr.isBlank()
                            ? alipayGatewayService.pagePayUrl(exist.getPayNo(), exist.getAmount(), subject)
                            : qr;
                    vo.setCodeUrl(codeUrl);
                    vo.setPaymentHtml(alipayGatewayService.pagePay(exist.getPayNo(), exist.getAmount(), subject));
                    // 与单笔支付同口径：链接落库，避免重开弹窗后查不到 code_url
                    paymentMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Payment>()
                            .eq(Payment::getId, exist.getId())
                            .set(Payment::getCodeUrl, codeUrl));
                } else if (realWechat && !Integer.valueOf(1).equals(exist.getMock())) {
                    String url = realWechatPayUrl(exist.getPayNo(), exist.getAmount(), groupNo, wantWechatH5, clientIp);
                    applyWechatUrl(vo, url, wantWechatH5);
                    paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                            .eq(Payment::getId, exist.getId())
                            .set(Payment::getCodeUrl, url));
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
            } else if (isWechatChannel(existing) && wechatPayGatewayService.enabled()
                    && !Integer.valueOf(1).equals(exist.getMock())) {
                WechatPayGatewayService.QueryResult q = wechatPayGatewayService.query(exist.getPayNo());
                if (q.paid()) {
                    paymentEventPublisher.publishConfirmed(userId, exist.getPayNo());
                    throw new BizException("该账单已完成微信支付，请刷新账单状态");
                }
                boolean closed = wechatPayGatewayService.close(exist.getPayNo());
                boolean safeVoid = closed
                        || "ORDER_NOT_EXIST".equals(q.subCode())
                        || "ORDER_CLOSED".equals(q.tradeState());
                if (!safeVoid) {
                    throw new BizException("微信支付账单暂时无法关闭（可能正在支付中），请完成支付或稍后再试");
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
            String html = alipayGatewayService.pagePay(payment.getPayNo(), payment.getAmount(), subject);
            // 与单笔支付同口径：code_url 先写入再入库，避免重开弹窗后查不到链接
            String qr = alipayGatewayService.precreate(payment.getPayNo(), payment.getAmount(), subject);
            String codeUrl = qr.isBlank()
                    ? alipayGatewayService.pagePayUrl(payment.getPayNo(), payment.getAmount(), subject)
                    : qr;
            payment.setCodeUrl(codeUrl);
            insertPayment(payment);
            PaymentVO vo = PaymentConfirmProcessor.toVO(payment, groupNo);
            vo.setPaymentHtml(html);
            vo.setCodeUrl(codeUrl);
            return vo;
        }
        if (realWechat) {
            payment.setChannel(want);
            payment.setMock(0);
            String url = realWechatPayUrl(payment.getPayNo(), payment.getAmount(), groupNo, wantWechatH5, clientIp);
            payment.setCodeUrl(url);
            insertPayment(payment);
            PaymentVO vo = PaymentConfirmProcessor.toVO(payment, groupNo);
            applyWechatUrl(vo, url, wantWechatH5);
            return vo;
        }
        payment.setChannel(want);
        payment.setMock(1);
        if (wantWechat || wantWechatH5) {
            Map<String, Object> mockParams = wechatPayGatewayService.mockPrepay(
                    payment.getPayNo(), payment.getAmount(), wantWechatH5);
            String mockCodeUrl = String.valueOf(mockParams.get("codeUrl"));
            payment.setCodeUrl(mockCodeUrl);
            insertPayment(payment);
            PaymentVO vo = PaymentConfirmProcessor.toVO(payment, groupNo);
            vo.setCodeUrl(mockCodeUrl);
            vo.setMock(1);
            return vo;
        }
        payment.setCodeUrl("mockpay://pay/" + payment.getPayNo() + "?channel=" + want);
        insertPayment(payment);
        return PaymentConfirmProcessor.toVO(payment, groupNo);
    }

    /**
     * 插入支付单：由数据库唯一索引 {@code uk_payment_pending} 兜底「同一订单/合单只能有一张待支付单」。
     * 并发重复提交时第二次插入会撞唯一键，转成可展示的业务提示，避免同一笔业务生成两张可支付的 PENDING 单。
     */
    private void insertPayment(Payment payment) {
        try {
            paymentMapper.insert(payment);
        } catch (DuplicateKeyException e) {
            throw new BizException("请勿重复提交，请刷新后重试");
        }
        // 支付发起埋点：单笔下单与跨店合单的所有分支都收敛到本方法，
        // 因此这里是「发起支付次数（按渠道）」唯一且不会漏计的位置
        businessMetrics.paymentInitiated(payment.getChannel());
    }

    @Override
    public PaymentVO confirmMock(Long userId, String payNo) {
        Payment payment = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, payNo).last("limit 1"));
        if (payment != null && "ALIPAY".equals(payment.getChannel())) {
            throw new BizException("支付宝订单请完成支付宝收银台支付，平台将按异步通知/查询结果确认");
        }
        if (payment != null && isWechatChannel(payment.getChannel())
                && !Integer.valueOf(1).equals(payment.getMock())) {
            throw new BizException("微信支付订单请完成扫码/微信内支付，平台将按异步通知/查询结果确认");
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
        // 微信待支付单：主动查单补偿（本地无公网 notify_url 或通知丢失时）
        if (isWechatChannel(payment.getChannel()) && "PENDING".equals(payment.getStatus())
                && wechatPayGatewayService.enabled() && !Integer.valueOf(1).equals(payment.getMock())) {
            WechatPayGatewayService.QueryResult query = wechatPayGatewayService.query(payment.getPayNo());
            if (query.paid()) {
                paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                        .eq(Payment::getId, payment.getId())
                        .eq(Payment::getStatus, "PENDING")
                        .set(Payment::getTransactionId,
                                StringUtils.hasText(query.transactionId())
                                        ? query.transactionId() : payment.getTransactionId()));
                try {
                    paymentEventPublisher.publishConfirmed(userId, payment.getPayNo());
                } catch (BizException e) {
                    log.warn("微信查单已支付但本地确认失败 payNo={}: {}", payment.getPayNo(), e.getMessage());
                }
                payment = paymentMapper.selectById(payment.getId());
            }
        }
        return PaymentConfirmProcessor.toVO(payment,
                payment.getGroupNo() != null ? payment.getGroupNo() : order.getOrderNo());
    }

    @Override
    public Map<String, Object> reconcilePendingAlipay() {
        return reconcilePending("ALIPAY", List.of("ALIPAY"), alipayGatewayService.enabled(), p -> {
            AlipayGatewayService.QueryResult q = alipayGatewayService.query(p.getPayNo());
            return new ChannelPaid(q.paid(), q.tradeNo());
        });
    }

    @Override
    public Map<String, Object> reconcilePendingWechat() {
        return reconcilePending("WECHAT", List.of("WECHAT", "WECHAT_H5"),
                wechatPayGatewayService.enabled(), p -> {
                    WechatPayGatewayService.QueryResult q = wechatPayGatewayService.query(p.getPayNo());
                    return new ChannelPaid(q.paid(), q.transactionId());
                });
    }

    /**
     * 真实渠道待支付单对账（支付宝 / 微信共用）。
     *
     * <p>近 24h 的 FAILED 也纳入：取消时会把支付单置失败，若关单失败而用户仍完成付款，
     * 只能靠渠道查询发现这笔钱，再由确认处理器按订单状态补确认或原路退款。</p>
     */
    private Map<String, Object> reconcilePending(String label, List<String> channels, boolean enabled,
                                                 java.util.function.Function<Payment, ChannelPaid> queryFn) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", enabled);
        int checked = 0;
        int settled = 0;
        if (!enabled) {
            out.put("checked", 0);
            out.put("settled", 0);
            return out;
        }
        LocalDateTime since = LocalDateTime.now().minusHours(24);
        int limit = Math.max(1, Math.min(reconcileBatchLimit, 200));
        LambdaQueryWrapper<Payment> wrapper = new LambdaQueryWrapper<Payment>()
                .in(Payment::getChannel, channels)
                .in(Payment::getStatus, "PENDING", "FAILED")
                .ge(Payment::getCreatedAt, since)
                .orderByAsc(Payment::getCreatedAt)
                .orderByAsc(Payment::getId)
                .last("limit " + limit);
        if ("WECHAT".equals(label)) {
            // mock 支付单没有真实资金，绝不查渠道
            wrapper.and(w -> w.isNull(Payment::getMock).or().eq(Payment::getMock, 0));
        }
        List<Payment> pendings = paymentMapper.selectList(wrapper);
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
                continue;
            }
            checked++;
            ChannelPaid query = queryFn.apply(p);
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
                log.info("{}对账入账成功 payNo={} bizNo={} tradeNo={}", label, p.getPayNo(), bizNo, query.tradeNo());
            } catch (BizException e) {
                log.error("{}对账查询已支付但本地确认失败 payNo={}: {}", label, p.getPayNo(), e.getMessage());
            }
        }
        out.put("checked", checked);
        out.put("settled", settled);
        return out;
    }

    private record ChannelPaid(boolean paid, String tradeNo) {
    }

    /** 真实微信支付链接：Native 返回 code_url，H5 返回 h5_url */
    private String realWechatPayUrl(String payNo, BigDecimal amount, String orderNo,
                                    boolean h5, String clientIp) {
        String subject = "鲜达生鲜订单 " + orderNo;
        return h5 ? wechatPayGatewayService.h5Pay(payNo, amount, subject, clientIp)
                : wechatPayGatewayService.nativePay(payNo, amount, subject);
    }

    private static void applyWechatUrl(PaymentVO vo, String url, boolean h5) {
        vo.setCodeUrl(url);
        if (h5) {
            vo.setMwebUrl(url);
        }
    }

    private static boolean isWechatChannel(String channel) {
        return "WECHAT".equals(channel) || "WECHAT_H5".equals(channel);
    }
}
