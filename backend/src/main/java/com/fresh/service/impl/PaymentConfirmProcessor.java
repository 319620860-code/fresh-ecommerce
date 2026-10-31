package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.common.PaymentConfirmHandler;
import com.fresh.dto.PaymentVO;
import com.fresh.dto.ColdChainIssueVO;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Payment;
import com.fresh.entity.Product;
import com.fresh.entity.SalesDaily;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.service.OrderService;
import com.fresh.service.ColdChainService;
import com.fresh.service.GreenService;
import com.fresh.service.InviteService;
import com.fresh.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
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
 * 完成「校验 → 原子 CAS 抢占支付单 → 累加销量/日汇总 → 订单置已支付」，
 * 全程以数据库原子更新（CAS）保证并发与重复消费幂等。</p>
 */
@Service
@RequiredArgsConstructor
public class PaymentConfirmProcessor implements PaymentConfirmHandler {

    private final PaymentMapper paymentMapper;
    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final ProductMapper productMapper;
    private final SalesDailyMapper salesDailyMapper;
    private final OrderService orderService;
    private final ColdChainService coldChainService;
    private final NotificationService notificationService;
    private final GreenService greenService;
    private final InviteService inviteService;
    /** 用于「商品失效取消订单」的独立事务（REQUIRES_NEW），见 {@link #cancelInvalidOrder} */
    private final PlatformTransactionManager transactionManager;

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
        Order order = orderMapper.selectById(payment.getOrderId());
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("支付单不存在");
        }
        if ("SUCCESS".equals(payment.getStatus())) {
            return toVO(payment, order.getOrderNo()); // 幂等：已成功直接返回
        }
        if (!"PENDING".equals(payment.getStatus())) {
            throw new BizException("支付单状态异常");
        }
        if (!"CREATED".equals(order.getStatus())) {
            throw new BizException("订单已取消或已支付，请刷新后重试");
        }

        // P2-2：支付前复查商品有效性（在架 / 未过期），把「为已失效商品付钱」堵在支付确认之前。
        // 注意不能用 stock>0 判定：库存在下单时已预占，买走最后一件后剩余库存就是 0，
        // 但那笔订单本身完全合法（真正的超卖由下单时的原子扣减把关）。
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        String invalidReason = findInvalidItemReason(items);
        if (invalidReason != null) {
            // 订单已无法履约：先在独立事务里取消（回补库存/释放名额/置支付单 FAILED），
            // 再抛业务异常告知用户。必须 REQUIRES_NEW —— 随后抛出的异常会回滚当前事务，
            // 若与取消动作同事务，取消也会被一起回滚，库存将一直悬挂。
            cancelInvalidOrder(order, invalidReason);
            throw new BizException("订单中的" + invalidReason + "，无法支付，已自动取消并释放库存，请重新下单");
        }

        // 1. 原子抢占支付单：仅当仍为 PENDING 时置成功（CAS）。
        //    防止重复点击/并发请求/重复消费两次通过校验，导致销量与销售额双累加。
        // 真实渠道（支付宝）已在通知/查询时写入 trade_no；演示渠道才按渠道名生成本地模拟流水号
        String transactionId = payment.getTransactionId() != null && !payment.getTransactionId().isBlank()
                ? payment.getTransactionId()
                : (payment.getChannel() == null || payment.getChannel().isBlank() ? "DEMO" : payment.getChannel())
                    + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 16).toUpperCase();
        int claimed = paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getPayNo, payNo)
                .eq(Payment::getStatus, "PENDING")
                .set(Payment::getStatus, "SUCCESS")
                .set(Payment::getTransactionId, transactionId)
                .set(Payment::getPaidAt, LocalDateTime.now()));
        if (claimed == 0) {
            // 并发失败：已被其他请求/消费者处理完成——按幂等返回或提示状态异常
            Payment current = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                    .eq(Payment::getPayNo, payNo).last("limit 1"));
            if (current != null && "SUCCESS".equals(current.getStatus())) {
                return toVO(current, order.getOrderNo());
            }
            throw new BizException("支付单状态异常，请刷新后重试");
        }

        // 2. 增加销量（库存已在下单时预占，此处只累计销量，避免二次扣减）
        for (OrderItem item : items) {
            productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, item.getProductId())
                    .setSql("sales = sales + " + item.getQuantity()));
            accumulateDailySales(order.getMerchantId(), item);
        }

        // 3. 订单置为已支付（markPaid 内部为 CAS 幂等，已取消/已支付不会重复处理）
        orderService.markPaid(order.getId());

        // 3.5 绿色账本：临期折扣成交的减碳记录与绿积分（订单号幂等，异常不影响支付）
        greenService.awardForOrder(order, items);

        // 3.6 邀请奖励：好友首单支付后发放双向积分（幂等）
        inviteService.rewardOnFirstPaid(order.getUserId());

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
        return toVO(payment, order.getOrderNo());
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
