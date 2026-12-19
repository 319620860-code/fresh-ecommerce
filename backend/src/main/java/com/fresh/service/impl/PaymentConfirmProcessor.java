package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.common.PaymentConfirmHandler;
import com.fresh.config.BusinessMetrics;
import com.fresh.dto.PaymentVO;
import com.fresh.dto.ColdChainIssueVO;
import com.fresh.entity.Order;
import com.fresh.entity.OrderGroup;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Payment;
import com.fresh.entity.Product;
import com.fresh.entity.SalesDaily;
import com.fresh.mapper.OrderGroupMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.service.AlipayGatewayService;
import com.fresh.service.OrderService;
import com.fresh.service.ColdChainService;
import com.fresh.service.GreenService;
import com.fresh.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 支付确认幂等核心。
 *
 * <p>无论本地同步还是 RocketMQ 消费，最终都由 {@link #processConfirmation(Long, String)}
 * 完成「校验 → 订单 CREATED→PAID 原子抢占 → 支付单 PENDING→SUCCESS 抢占 → 累加销量/日汇总」，
 * 全程以数据库原子更新（CAS）保证并发与重复消费幂等。</p>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class PaymentConfirmProcessor implements PaymentConfirmHandler {

    private final PaymentMapper paymentMapper;
    private final OrderMapper orderMapper;
    private final OrderGroupMapper orderGroupMapper;
    private final OrderItemMapper orderItemMapper;
    private final ProductMapper productMapper;
    private final SalesDailyMapper salesDailyMapper;
    private final OrderService orderService;
    /** 重复支付自动退款（P1-2）：独立事务，不修改 OrderService 接口契约 */
    private final RefundService refundService;
    private final ColdChainService coldChainService;
    private final NotificationService notificationService;
    private final GreenService greenService;
    private final AlipayGatewayService alipayGatewayService;
    /** 用于「商品失效取消订单」的独立事务（REQUIRES_NEW），见 {@link #cancelInvalidOrder} */
    private final PlatformTransactionManager transactionManager;
    /** 业务指标埋点（/actuator/prometheus）：支付确认成功单数与成交金额 */
    private final BusinessMetrics businessMetrics;

    /**
     * 支付确认幂等处理：校验所有权与状态后，以单库原子 CAS（status=PENDING → SUCCESS）
     * 抢占支付单，再累加销量、日汇总、置订单已支付。重复调用（并发/重复消费）天然幂等。
     */
    @Transactional
    public PaymentVO processConfirmation(Long userId, String payNo) {
        Payment payment = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, payNo).last("limit 1"));
        if (payment == null) {
            throw new BizException("支付单不存在");
        }
        // 跨店合单支付：一笔渠道交易覆盖一组店铺订单，走组级确认（组级 CAS + 子单全成功）
        if (payment.getGroupNo() != null && !payment.getGroupNo().isBlank()) {
            return processGroupConfirmation(userId, payment);
        }
        Order order = orderMapper.selectById(payment.getOrderId());
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("支付单不存在");
        }
        if ("SUCCESS".equals(payment.getStatus())) {
            return confirmAlreadySuccess(payment, order);
        }
        if ("REFUNDED".equals(payment.getStatus()) || "REFUNDING".equals(payment.getStatus())) {
            // 已补偿退款（订单关闭后才收到钱）：幂等返回，避免渠道通知/回查无限重试
            return toVO(payment, order.getOrderNo());
        }
        if (!"PENDING".equals(payment.getStatus())) {
            // 本地已是 FAILED（典型：取消订单时被置失败）不代表渠道没收到钱：
            // 关单失败或用户恰好在取消后完成付款时，必须先向渠道核实再决定补确认还是退款。
            if (!channelPaid(payment)) {
                throw new BizException("支付单状态异常");
            }
            String transactionId = resolveTransactionId(payment);
            if ("CANCELLED".equals(order.getStatus())) {
                refundAfterRollback(order.getOrderNo(), payment.getPayNo());
                throw new BizException("订单已关闭，支付款将原路退回");
            }
            if (!"CREATED".equals(order.getStatus())) {
                // 订单已支付过或状态异常：交给统一分支补写支付单/幂等返回
                return handleOrderCasFailed(payment, order, transactionId);
            }
            // 订单仍待支付（如切换渠道后旧支付单被置 FAILED 但用户实际付了旧码）：继续走正常确认，
            // 下面的支付单 CAS 允许 PENDING/FAILED → SUCCESS
        }

        // P2-2：支付前复查商品有效性（在架 / 未过期），把「为已失效商品付钱」堵在支付确认之前。
        // 注意不能用 stock>0 判定：库存在下单时已预占，买走最后一件后剩余库存就是 0，
        // 但那笔订单本身完全合法（真正的超卖由下单时的原子扣减把关）。
        // 只在待支付订单上复查：已关闭/已支付的历史不一致状态交给下面的订单 CAS 分支，
        // 否则会把「重复回调」误判成商品失效并再次取消。
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        if ("CREATED".equals(order.getStatus())) {
            String invalidReason = findInvalidItemReason(items);
            if (invalidReason != null) {
                // 订单已无法履约：先在独立事务里取消（回补库存/释放名额/置支付单 FAILED），
                // 再抛业务异常告知用户。必须 REQUIRES_NEW —— 随后抛出的异常会回滚当前事务，
                // 若与取消动作同事务，取消也会被一起回滚，库存将一直悬挂。
                cancelInvalidOrder(order, invalidReason);
                throw new BizException("订单中的" + invalidReason + "，无法支付，已自动取消并释放库存，请重新下单");
            }
        }

        // 真实渠道（支付宝）已在通知/查询时写入 trade_no；演示渠道才按渠道名生成本地模拟流水号
        String transactionId = resolveTransactionId(payment);

        // 1. 订单 CAS 准入：先把 CREATED→PAID 抢下来，才允许把支付单置成功。
        //    这保证与超时取消/用户取消并发时不会出现「钱收了、单已取消、库存已回补」的永久不一致；
        //    markPaid 失败必须处理，不能像旧实现那样静默继续。
        boolean paid = orderService.markPaid(order.getId());
        if (!paid) {
            return handleOrderCasFailed(payment, order, transactionId);
        }

        // 2. 原子抢占支付单：PENDING/FAILED → SUCCESS（CAS）。
        //    FAILED 能走到这里，说明上面已向渠道核实确实收到钱；
        //    防止重复点击/并发请求/重复消费两次通过校验，导致销量与销售额双累加。
        int claimed = paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getPayNo, payNo)
                .in(Payment::getStatus, "PENDING", "FAILED")
                .set(Payment::getStatus, "SUCCESS")
                .set(Payment::getTransactionId, transactionId)
                .set(Payment::getPaidAt, LocalDateTime.now()));
        if (claimed == 0) {
            // 订单 CAS 只有一个赢家，走到这里说明支付单被异常改动（如渠道置 FAILED），
            // 抛异常回滚订单 PAID，交给下一次回调/回查重试。
            Payment current = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                    .eq(Payment::getPayNo, payNo).last("limit 1"));
            if (current != null && "SUCCESS".equals(current.getStatus())) {
                return toVO(current, order.getOrderNo());
            }
            throw new BizException("支付单状态异常，请刷新后重试");
        }

        // 3. 订单已置 PAID 成功后才累加销量（库存已在下单时预占，此处只累计销量，避免二次扣减）
        for (OrderItem item : items) {
            productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, item.getProductId())
                    .setSql("sales = sales + " + item.getQuantity()));
            accumulateDailySales(order.getMerchantId(), item);
        }

        // 4. 绿色账本：临期折扣成交的减碳记录与绿积分（订单号幂等，异常不影响支付）
        greenService.awardForOrder(order, items);

        // 邀请奖励口径已变更：改为「首单完成（确认收货）」后发放，见 OrderServiceImpl.receive / AutoReceiveTask

        // 支付后温控复查：异常时立刻告知「暂缓发货 + 可无责退款」，而不是等商家点发货才暴露
        ColdChainIssueVO coldHold = coldChainService.findBreach(
                items.stream().map(OrderItem::getProductId).toList());
        if (coldHold != null) {
            notificationService.create(order.getUserId(), "ORDER", "温控异常，暂缓发货",
                    "订单 " + order.getOrderNo() + " 因温控异常暂缓发货（「" + coldHold.getProductName()
                            + "」当前 " + coldHold.getTemp() + "℃，合规 " + coldHold.getZoneMin() + "~"
                            + coldHold.getZoneMax() + "℃），商家正在复检；超时可无责取消退款。",
                    "COLDHOLD:" + order.getOrderNo(), "/order/" + order.getOrderNo());
        }

        payment.setStatus("SUCCESS");
        payment.setTransactionId(transactionId);
        payment.setPaidAt(LocalDateTime.now());
        // 走到这里说明「订单 CAS + 支付单 CAS」双双成功，是本笔支付唯一一次真实入账，计一次指标
        businessMetrics.paymentConfirmed(payment.getChannel(), payment.getAmount());
        return toVO(payment, order.getOrderNo());
    }

    /**
     * 组级支付确认（跨店合单支付）。
     *
     * <p>规则：组状态 CREATED→PAID 用 CAS 抢占，随后全部子单必须 CREATED→PAID 成功；
     * 任一子单抢占失败就整组回滚（事务回滚后子单仍是 CREATED，绝不出现「一半成功」），
     * 并把这笔已到账的钱全额原路退回、取消整组子单（释放库存/券/积分）、关闭组账单。</p>
     *
     * <p>组级操作放在独立事务（REQUIRES_NEW）里，外层事务只做读，回滚后补偿不会被一起回滚。</p>
     */
    private PaymentVO processGroupConfirmation(Long userId, Payment payment) {
        OrderGroup group = orderGroupMapper.selectOne(new LambdaQueryWrapper<OrderGroup>()
                .eq(OrderGroup::getGroupNo, payment.getGroupNo()).last("limit 1"));
        if (group == null || !group.getUserId().equals(userId)) {
            throw new BizException("支付单不存在");
        }
        List<Order> children = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getGroupNo, group.getGroupNo())
                .orderByAsc(Order::getId));
        if (children.isEmpty()) {
            throw new BizException("账单内没有可支付的订单");
        }

        // 幂等：支付单已是终态（成功/退款中/已退款）直接返回；组已关闭则确保退款已发起
        if ("SUCCESS".equals(payment.getStatus()) || "REFUNDED".equals(payment.getStatus())
                || "REFUNDING".equals(payment.getStatus())) {
            if (OrderGroup.STATUS_CLOSED.equals(group.getStatus())) {
                refundClosedGroup(group, payment, "账单已关闭，支付款原路退回");
            }
            return toVO(payment, group.getGroupNo());
        }

        if (OrderGroup.STATUS_CLOSED.equals(group.getStatus())) {
            // 组已关闭（如超时/整组回滚）但钱到了：必须原路全额退款
            refundClosedGroup(group, payment, "账单已关闭，支付款原路退回");
            throw new BizException("账单已关闭，支付款将原路退回");
        }

        if (OrderGroup.STATUS_PAID.equals(group.getStatus())) {
            // 历史半完成：组已入账但支付单未置成功 / 个别子单仍是待支付 → 补齐，不重复累加销量
            repairPaymentSuccess(payment, resolveTransactionId(payment));
            for (Order child : children) {
                if ("CREATED".equals(child.getStatus())) {
                    orderService.markPaid(child.getId());
                }
            }
            Payment latest = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                    .eq(Payment::getPayNo, payment.getPayNo()).last("limit 1"));
            return toVO(latest == null ? payment : latest, group.getGroupNo());
        }

        String transactionId = resolveTransactionId(payment);
        try {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            template.execute(status -> {
                // 1. 组级 CAS：同一账单只有一个确认赢家
                int groupClaimed = orderGroupMapper.update(null, new LambdaUpdateWrapper<OrderGroup>()
                        .eq(OrderGroup::getId, group.getId())
                        .eq(OrderGroup::getStatus, OrderGroup.STATUS_CREATED)
                        .set(OrderGroup::getStatus, OrderGroup.STATUS_PAID)
                        .set(OrderGroup::getPayNo, payment.getPayNo()));
                if (groupClaimed == 0) {
                    throw new GroupClaimException();
                }
                // 2. 全部子单 CREATED→PAID；任一张失败 → 抛异常让整组事务回滚（子单不置 PAID）
                for (Order child : children) {
                    if (!orderService.markPaid(child.getId())) {
                        throw new GroupRollbackException(child.getOrderNo());
                    }
                    settleChildAfterPaid(child);
                }
                // 3. 支付单最后抢占：PENDING/FAILED → SUCCESS（CAS）
                int payClaimed = paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                        .eq(Payment::getPayNo, payment.getPayNo())
                        .in(Payment::getStatus, "PENDING", "FAILED")
                        .set(Payment::getStatus, "SUCCESS")
                        .set(Payment::getTransactionId, transactionId)
                        .set(Payment::getPaidAt, LocalDateTime.now()));
                if (payClaimed == 0) {
                    throw new GroupRollbackException(payment.getPayNo());
                }
                return null;
            });
        } catch (GroupRollbackException e) {
            // 事务已回滚（组仍 CREATED、子单仍 CREATED），在事务完成后再整组退款 + 取消子单 + 关闭组
            compensateClosedGroup(group, payment, "组内订单 " + e.bizNo + " 已不可支付");
            throw new BizException("账单内订单已变更，本次支付已全额原路退回");
        } catch (GroupClaimException e) {
            OrderGroup latest = orderGroupMapper.selectById(group.getId());
            if (latest != null && OrderGroup.STATUS_PAID.equals(latest.getStatus())) {
                repairPaymentSuccess(payment, transactionId);
                Payment cur = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                        .eq(Payment::getPayNo, payment.getPayNo()).last("limit 1"));
                return toVO(cur == null ? payment : cur, group.getGroupNo());
            }
            if (latest != null && OrderGroup.STATUS_CLOSED.equals(latest.getStatus())) {
                refundClosedGroup(latest, payment, "账单已关闭，支付款原路退回");
                throw new BizException("账单已关闭，支付款将原路退回");
            }
            throw new BizException("账单状态已变更，请刷新后重试");
        }

        Payment latest = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, payment.getPayNo()).last("limit 1"));
        // 组级 CAS + 支付单 CAS 均已成功：整组订单完成入账，按组总金额计一次指标
        businessMetrics.paymentConfirmed(payment.getChannel(), payment.getAmount());
        return toVO(latest == null ? payment : latest, group.getGroupNo());
    }

    /** 子单置 PAID 后的统计与提醒（与单订单确认口径一致，逐单各自累加） */
    private void settleChildAfterPaid(Order child) {
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, child.getId()));
        for (OrderItem item : items) {
            productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, item.getProductId())
                    .setSql("sales = sales + " + item.getQuantity()));
            accumulateDailySales(child.getMerchantId(), item);
        }
        greenService.awardForOrder(child, items);
        ColdChainIssueVO coldHold = coldChainService.findBreach(
                items.stream().map(OrderItem::getProductId).toList());
        if (coldHold != null) {
            notificationService.create(child.getUserId(), "ORDER", "温控异常，暂缓发货",
                    "订单 " + child.getOrderNo() + " 因温控异常暂缓发货（「" + coldHold.getProductName()
                            + "」当前 " + coldHold.getTemp() + "℃，合规 " + coldHold.getZoneMin() + "~"
                            + coldHold.getZoneMax() + "℃），商家正在复检；超时可无责取消退款。",
                    "COLDHOLD:" + child.getOrderNo(), "/order/" + child.getOrderNo());
        }
    }

    /** 支付单已入账时的幂等补齐：PENDING/FAILED → SUCCESS */
    private void repairPaymentSuccess(Payment payment, String transactionId) {
        if ("SUCCESS".equals(payment.getStatus())) {
            return;
        }
        paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getPayNo, payment.getPayNo())
                .in(Payment::getStatus, "PENDING", "FAILED")
                .set(Payment::getStatus, "SUCCESS")
                .set(Payment::getTransactionId, transactionId)
                .set(Payment::getPaidAt, LocalDateTime.now()));
    }

    /**
     * 整组回滚的补偿：等外层事务结束（回滚完成、释放订单行锁）后，取消全部子单（回补库存/券/积分）、
     * 原路全额退款、把组账单置 CLOSED。全部动作均幂等，重复回调不会二次退款。
     */
    private void compensateClosedGroup(OrderGroup group, Payment payment, String reason) {
        Runnable task = () -> {
            List<Order> children = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                    .eq(Order::getGroupNo, group.getGroupNo()));
            for (Order child : children) {
                if ("CREATED".equals(child.getStatus())) {
                    orderService.systemCancel(child.getOrderNo(), reason);
                }
            }
            closeGroup(group, reason);
            refundClosedGroup(group, payment, reason);
        };
        runAfterCompletion(task);
    }

    /** 组账单关闭（CREATED→CLOSED，幂等） */
    private void closeGroup(OrderGroup group, String reason) {
        orderGroupMapper.update(null, new LambdaUpdateWrapper<OrderGroup>()
                .eq(OrderGroup::getId, group.getId())
                .eq(OrderGroup::getStatus, OrderGroup.STATUS_CREATED)
                .set(OrderGroup::getStatus, OrderGroup.STATUS_CLOSED)
                .set(OrderGroup::getCloseReason, reason));
    }

    /** 组支付全额原路退款（复用订单关闭退款链路，幂等键 = "PC"+payNo） */
    private void refundClosedGroup(OrderGroup group, Payment payment, String reason) {
        closeGroup(group, reason);
        orderService.refundClosedOrder(group.getGroupNo(), payment.getPayNo(), reason);
        Payment latest = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, payment.getPayNo()).last("limit 1"));
        if (latest != null) {
            payment.setStatus(latest.getStatus());
            payment.setRefundNo(latest.getRefundNo());
            payment.setRefundAmount(latest.getRefundAmount());
            payment.setRefundTime(latest.getRefundTime());
        }
    }

    /** 有事务上下文时挂到 afterCompletion（回滚后执行），否则立即执行 */
    private void runAfterCompletion(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    /** 组级 CAS 被并发抢占 */
    private static class GroupClaimException extends RuntimeException {
    }

    /** 子单抢占失败，需整组回滚 */
    private static class GroupRollbackException extends RuntimeException {
        private final String bizNo;

        GroupRollbackException(String bizNo) {
            super("group rollback");
            this.bizNo = bizNo;
        }
    }

    /**
     * 支付单已是 SUCCESS 的幂等分支。
     *
     * <p>正常重复回调/重复消费直接返回。但历史竞态可能留下「支付单 SUCCESS + 订单已取消」，
     * 旧实现会在此直接 return，导致钱收了、单关了却永远不退款；这里必须主动补偿退款。</p>
     */
    private PaymentVO confirmAlreadySuccess(Payment payment, Order order) {
        if ("CANCELLED".equals(order.getStatus())) {
            // 独立事务内把支付单置 REFUNDING/REFUNDED 并发起原路退款，本方法随后无异常，事务正常提交。
            orderService.refundClosedOrder(order.getOrderNo(), payment.getPayNo(), "支付确认时订单已关闭");
            Payment latest = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                    .eq(Payment::getPayNo, payment.getPayNo()).last("limit 1"));
            if (latest != null) {
                payment.setStatus(latest.getStatus());
                payment.setRefundNo(latest.getRefundNo());
                payment.setRefundAmount(latest.getRefundAmount());
                payment.setRefundTime(latest.getRefundTime());
            }
        } else if ("CREATED".equals(order.getStatus())) {
            // 历史数据修复：支付单已 SUCCESS 但订单仍是待支付（旧实现异常中断），
            // 补推进 PAID（markPaid 为 CAS，积分/通知只发放一次），不重复累加销量。
            // 但“读到 CREATED”可能是事务快照的旧值，若并发取消已提交，CAS 会失败；
            // 此时必须按当前读补做补偿退款，不能静默忽略返回值。
            if (!orderService.markPaid(order.getId())) {
                Order latest = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                        .eq(Order::getId, order.getId()).last("FOR UPDATE"));
                if (latest != null && "CANCELLED".equals(latest.getStatus())) {
                    refundAfterRollback(order.getOrderNo(), payment.getPayNo());
                }
            }
        }
        return toVO(payment, order.getOrderNo());
    }

    /**
     * 订单 CAS 抢占失败：区分「重复回调」与「订单已关闭」两种语义。
     *
     * <ul>
     *   <li>订单已支付（PAID 及之后）：说明另一个请求已成功，补写支付单后幂等返回，<b>绝不退款</b>；</li>
     *   <li>订单已取消：库存/优惠券/名额均已回补，把已收的钱原路退回并告警，然后抛业务异常；</li>
     *   <li>其他状态：提示刷新重试，不做任何资金动作。</li>
     * </ul>
     */
    private PaymentVO handleOrderCasFailed(Payment payment, Order order, String transactionId) {
        // 必须用当前读：RR 一致性读可能仍返回事务开始时的 CREATED，
        // 导致“实际已被取消”被判成“状态异常”，既不退款也不告警。
        Order latest = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getId, order.getId()).last("FOR UPDATE"));
        if (latest != null && isPaidOrAfter(latest.getStatus())) {
            Payment current = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                    .eq(Payment::getPayNo, payment.getPayNo()).last("limit 1"));
            if (current != null && !"SUCCESS".equals(current.getStatus()) && hasOtherSuccessPayment(payment)) {
                // P1-2：同一订单/合单已有一笔成功支付，本笔是重复扣款 —— 不能再补记 SUCCESS，
                // 必须原路退回。退款放 afterCompletion，等外层事务回滚释放订单行锁后执行。
                refundDuplicateAfterCompletion(payment.getPayNo());
                throw new BizException("检测到重复支付，本笔支付款将原路退回");
            }
            if (current != null && !"SUCCESS".equals(current.getStatus())) {
                int repaired = paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                        .eq(Payment::getPayNo, payment.getPayNo())
                        .in(Payment::getStatus, "PENDING", "FAILED")
                        .set(Payment::getStatus, "SUCCESS")
                        .set(Payment::getTransactionId, transactionId)
                        .set(Payment::getPaidAt, LocalDateTime.now()));
                if (repaired > 0) {
                    current.setStatus("SUCCESS");
                    current.setTransactionId(transactionId);
                    current.setPaidAt(LocalDateTime.now());
                } else {
                    current = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                            .eq(Payment::getPayNo, payment.getPayNo()).last("limit 1"));
                }
            }
            return toVO(current == null ? payment : current, order.getOrderNo());
        }
        if (latest != null && "CANCELLED".equals(latest.getStatus())) {
            // 订单已关闭：此时本事务里 markPaid 的「条件更新」虽然 0 行，但 InnoDB 仍可能持有该行锁，
            // 若立即开 REQUIRES_NEW 去更新同一订单行会自阻塞。因此把补偿退款放到 afterCompletion，
            // 等外层事务回滚、锁释放后再执行；然后再抛异常告知用户。
            refundAfterRollback(order.getOrderNo(), payment.getPayNo());
            throw new BizException("订单已关闭，支付款将原路退回");
        }
        throw new BizException("订单状态已变更，请刷新后重试");
    }

    private void refundAfterRollback(String orderNo, String payNo) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    orderService.refundClosedOrder(orderNo, payNo, "支付确认时订单已关闭");
                }
            });
        } else {
            // 无事务上下文（单测/直接调用）时立即执行
            orderService.refundClosedOrder(orderNo, payNo, "支付确认时订单已关闭");
        }
    }

    /**
     * 同一订单（或同一合单）是否已存在其它 SUCCESS 支付单。
     * 存在即说明本笔是重复扣款，不能再补记成功，必须退款。
     */
    private boolean hasOtherSuccessPayment(Payment payment) {
        LambdaQueryWrapper<Payment> q = new LambdaQueryWrapper<Payment>()
                .eq(Payment::getStatus, "SUCCESS")
                .ne(Payment::getPayNo, payment.getPayNo());
        String groupNo = payment.getGroupNo();
        if (groupNo != null && !groupNo.isBlank()) {
            q.eq(Payment::getGroupNo, groupNo);
        } else {
            q.eq(Payment::getOrderId, payment.getOrderId());
        }
        return !paymentMapper.selectList(q).isEmpty();
    }

    /** 重复支付退款：等外层事务结束后独立事务执行（幂等） */
    private void refundDuplicateAfterCompletion(String payNo) {
        runAfterCompletion(() -> {
            try {
                refundService.refundDuplicatePayment(payNo, "检测到同一订单/合单重复支付，自动原路退款");
            } catch (Exception e) {
                log.error("重复支付自动退款失败，需人工处理 payNo={}: {}", payNo, e.getMessage(), e);
            }
        });
    }

    /**
     * 向渠道核实这笔支付是否真的到账。
     *
     * <p>本地状态（FAILED）可能是取消/切换渠道写入的，不能作为“没收到钱”的依据；
     * 渠道未配置或查询失败时按未确认处理（不触发退款，交由下一次回调/对账重试）。</p>
     */
    private boolean channelPaid(Payment payment) {
        if (payment.getPayNo() == null || !"ALIPAY".equals(payment.getChannel())) {
            return false;
        }
        try {
            AlipayGatewayService.QueryResult result = alipayGatewayService.query(payment.getPayNo());
            return result != null && result.paid();
        } catch (Exception e) {
            log.warn("渠道支付状态核实失败 payNo={}: {}", payment.getPayNo(), e.getMessage());
            return false;
        }
    }

    private boolean isPaidOrAfter(String status) {
        return "PAID".equals(status) || "SHIPPED".equals(status)
                || "DELIVERED".equals(status) || "COMPLETED".equals(status);
    }

    private String resolveTransactionId(Payment payment) {
        if (payment.getTransactionId() != null && !payment.getTransactionId().isBlank()) {
            return payment.getTransactionId();
        }
        return (payment.getChannel() == null || payment.getChannel().isBlank() ? "DEMO" : payment.getChannel())
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 16).toUpperCase();
    }

    /**
     * 复查订单内商品是否仍可履约（P2-2）。
     *
     * @return 不可履约原因；全部正常返回 {@code null}
     */
    private String findInvalidItemReason(List<OrderItem> items) {
        LocalDate today = LocalDate.now();
        for (OrderItem item : items) {
            Product product = productMapper.selectById(item.getProductId());
            if (product == null) {
                return "商品已删除";
            }
            if (!Integer.valueOf(1).equals(product.getStatus())) {
                return "商品「" + product.getName() + "」已下架";
            }
            // 与 ExpiryWriteOffTask 同一口径：到期日严格早于今天视为已过期
            if (product.getExpiryDate() != null && product.getExpiryDate().isBefore(today)) {
                return "商品「" + product.getName() + "」已过保质期";
            }
        }
        return null;
    }

    /**
     * 在独立事务中取消「商品已失效」的订单：外层随后会抛业务异常回滚，
     * 因此取消必须走 REQUIRES_NEW 先落库，否则库存/名额会被一起回滚而永久悬挂。
     */
    private void cancelInvalidOrder(Order order, String reason) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.execute(status -> {
            orderService.systemCancel(order.getOrderNo(), "商品失效自动取消：" + reason);
            return null;
        });
    }

    /**
     * 销量日汇总累加（销量预测数据源）：当日无记录则插入，有则累加。
     *
     * <p>并发安全：先走原子 {@code UPDATE ... SET quantity = quantity + n}（0 行=当日首单再 INSERT）；
     * INSERT 撞唯一键 uk_date_product（并发首单）时回退为累加更新。</p>
     */
    private void accumulateDailySales(Long merchantId, OrderItem item) {
        LocalDate today = LocalDate.now();
        BigDecimal amount = (item.getPrice() == null ? BigDecimal.ZERO : item.getPrice())
                .multiply(BigDecimal.valueOf(item.getQuantity()));
        String incSql = "quantity = quantity + " + item.getQuantity()
                + ", amount = amount + " + amount.toPlainString();
        int updated = salesDailyMapper.update(null, new LambdaUpdateWrapper<SalesDaily>()
                .eq(SalesDaily::getStatDate, today)
                .eq(SalesDaily::getProductId, item.getProductId())
                .setSql(incSql));
        if (updated > 0) {
            return;
        }
        SalesDaily sd = new SalesDaily();
        sd.setStatDate(today);
        sd.setProductId(item.getProductId());
        sd.setMerchantId(merchantId);
        sd.setQuantity(item.getQuantity());
        sd.setAmount(amount);
        try {
            salesDailyMapper.insert(sd);
        } catch (DuplicateKeyException e) {
            // 并发首单：另一请求刚插入同一 (stat_date, product_id)，本请求转为累加
            int retried = salesDailyMapper.update(null, new LambdaUpdateWrapper<SalesDaily>()
                    .eq(SalesDaily::getStatDate, today)
                    .eq(SalesDaily::getProductId, item.getProductId())
                    .setSql(incSql));
            if (retried == 0) {
                throw e;
            }
        }
    }

    public static PaymentVO toVO(Payment p, String orderNo) {
        PaymentVO vo = new PaymentVO();
        vo.setId(p.getId());
        vo.setPayNo(p.getPayNo());
        vo.setOrderId(p.getOrderId());
        vo.setOrderNo(orderNo);
        vo.setChannel(p.getChannel());
        vo.setAmount(p.getAmount());
        vo.setStatus(p.getStatus());
        vo.setMock(p.getMock());
        vo.setTransactionId(p.getTransactionId());
        vo.setCodeUrl(p.getCodeUrl());
        // 微信 H5 渠道：code_url 即 h5_url，同步回填 mwebUrl 供前端跳转
        if ("WECHAT_H5".equals(p.getChannel())) {
            vo.setMwebUrl(p.getCodeUrl());
        }
        vo.setCreatedAt(p.getCreatedAt());
        vo.setPaidAt(p.getPaidAt());
        vo.setRefundNo(p.getRefundNo());
        vo.setRefundAmount(p.getRefundAmount());
        vo.setRefundTime(p.getRefundTime());
        return vo;
    }

    public static String generatePayNo() {
        return "P" + new java.text.SimpleDateFormat("yyyyMMddHHmmss").format(new java.util.Date())
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 8).toUpperCase();
    }
}
