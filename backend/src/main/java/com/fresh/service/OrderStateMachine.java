package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.entity.Order;
import com.fresh.entity.OrderGroup;
import com.fresh.mapper.OrderGroupMapper;
import com.fresh.mapper.OrderMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 订单状态迁移的唯一入口：把散落在订单/退款/履约流程里的 CAS 条件与状态字段写入集中到一处，
 * 供 {@code OrderServiceImpl}、退款与配送服务复用，避免同一迁移在不同路径上口径漂移。
 *
 * <p>本类只负责「状态怎么变」，不负责「变更后还要做什么」（库存回补、通知、结算等仍由调用方编排）。
 * 方法返回受影响行数（0 表示前置状态已被并发改变），由调用方决定抛错还是幂等跳过。</p>
 */
@Component
public class OrderStateMachine {

    private final OrderMapper orderMapper;
    private final OrderGroupMapper orderGroupMapper;

    public OrderStateMachine(OrderMapper orderMapper, OrderGroupMapper orderGroupMapper) {
        this.orderMapper = orderMapper;
        this.orderGroupMapper = orderGroupMapper;
    }

    /** 待支付 → 已支付（CAS：仅 CREATED 生效，已取消/已支付不覆盖） */
    public int markPaid(Long orderId, LocalDateTime payTime) {
        return orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, orderId)
                .eq(Order::getStatus, "CREATED")
                .set(Order::getStatus, "PAID")
                .set(Order::getPayTime, payTime));
    }

    /** 待支付 → 已取消（CAS：仅 CREATED 生效，防与支付回调/超时任务并发双回补） */
    public int cancelCreated(Order order, String reason) {
        return orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, "CREATED")
                .set(Order::getStatus, "CANCELLED")
                .set(Order::getCancelReason, reason));
    }

    /** 已支付未发货 → 已取消并标记已退款（CAS：PAID 且 shipTime 为空，防与发货/退款审核并发双扣） */
    public int cancelPaidUnshipped(Order order, String reason, String refundNo, BigDecimal refundAmount,
                                   LocalDateTime now, String auditRemark) {
        return orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, "PAID")
                .isNull(Order::getShipTime)
                .set(Order::getStatus, "CANCELLED")
                .set(Order::getCancelReason, reason)
                .set(Order::getRefundStatus, "REFUNDED")
                .set(Order::getRefundNo, refundNo)
                .set(Order::getRefundAmount, refundAmount)
                .set(Order::getRefundReason, reason)
                .set(Order::getRefundApplyTime, now)
                .set(Order::getRefundTime, now)
                .set(Order::getRefundAuditRemark, auditRemark));
    }

    /** 已送达 → 已完成（CAS：仅 DELIVERED 生效，防重复确认收货） */
    public int completeDelivered(Order order, LocalDateTime receiveTime) {
        LambdaUpdateWrapper<Order> update = new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, "DELIVERED")
                .set(Order::getStatus, "COMPLETED");
        // 收货时间=实际送达时间：手动确认只改状态，不回写时间，否则用户晚点确认会把
        // 准时单算成迟到（SLA/售后窗口/结算全部按 receiveTime 取数）。
        // 以数据库当前值为准做 IFNULL：即使调用方拿到的是 receive_time 为空的历史快照，
        // 重复确认/并发确认也不会刷新已落库的收货时间，7 天售后窗口不会漂移。
        String ts = receiveTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        update.setSql("receive_time = IFNULL(receive_time, '" + ts + "')");
        return orderMapper.update(null, update);
    }

    /** 合单组 CREATED → CLOSED（组级 CAS，与支付确认的 CREATED → PAID 互斥） */
    public int closeGroupCreated(OrderGroup group, String closeReason, LocalDateTime now) {
        return orderGroupMapper.update(null, new LambdaUpdateWrapper<OrderGroup>()
                .eq(OrderGroup::getId, group.getId())
                .eq(OrderGroup::getStatus, OrderGroup.STATUS_CREATED)
                .set(OrderGroup::getStatus, OrderGroup.STATUS_CLOSED)
                .set(OrderGroup::getCloseReason, closeReason)
                .set(OrderGroup::getUpdateTime, now));
    }

    /** 退款申请 → 审核中（NONE/REJECTED/PARTIAL_REFUNDED → APPLIED，防并发重复申请） */
    public int claimRefundApplied(Order order, String refundNo, String reason, BigDecimal refundAmount,
                                  LocalDateTime applyTime) {
        return orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .and(w -> w.eq(Order::getRefundStatus, "NONE")
                        .or().eq(Order::getRefundStatus, "REJECTED")
                        .or().eq(Order::getRefundStatus, "PARTIAL_REFUNDED"))
                .set(Order::getRefundStatus, "APPLIED")
                .set(Order::getRefundNo, refundNo)
                .set(Order::getRefundReason, reason)
                .set(Order::getRefundAmount, refundAmount)
                .set(Order::getRefundApplyTime, applyTime)
                .set(Order::getRefundAuditRemark, null));
    }

    /** 退款审核驳回（APPLIED → REJECTED） */
    public int rejectRefund(Order order, String auditRemark) {
        return orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getRefundStatus, "APPLIED")
                .set(Order::getRefundStatus, "REJECTED")
                .set(Order::getRefundAuditRemark, auditRemark));
    }

    /** 退款审核同意（APPLIED → APPROVED，防重复点击/双人审核双倍退款） */
    public int approveRefund(Order order, String auditRemark) {
        return orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getRefundStatus, "APPLIED")
                .set(Order::getRefundStatus, "APPROVED")
                .set(Order::getRefundAuditRemark, auditRemark));
    }

    /** 平台判退（REJECTED → APPROVED，把已驳回退款单重新置为可执行） */
    public int approveRefundFromRejected(Order order, String remark) {
        return orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getRefundStatus, "REJECTED")
                .set(Order::getRefundStatus, "APPROVED")
                .set(Order::getRefundAuditRemark, remark));
    }

    /** 全额退款执行：订单置已取消并标记已退款（原状态可为 PAID/SHIPPED/DELIVERED/COMPLETED） */
    public int markCancelledByRefund(Order order, String cancelReason, LocalDateTime now) {
        return orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getStatus, "CANCELLED")
                .set(Order::getCancelReason, cancelReason)
                .set(Order::getRefundStatus, "REFUNDED")
                .set(Order::getRefundTime, now));
    }

    /** 部分退款执行：订单状态不动，累计部分退款额在 SQL 内自增（已取消订单不写） */
    public int markPartialRefunded(Order order, BigDecimal amount, LocalDateTime now) {
        return orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .ne(Order::getStatus, "CANCELLED")
                .set(Order::getRefundStatus, "PARTIAL_REFUNDED")
                .set(Order::getRefundTime, now)
                .setSql("partial_refund_amount = COALESCE(partial_refund_amount, 0) + "
                        + amount.toPlainString()));
    }

    /** 自有运力结构性不可派：CAS 抢占后切平台渠道（仅 PAID、未挂骑手、无平台运单） */
    public int switchToPlatform(Order order) {
        return orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, "PAID")
                .isNull(Order::getRiderId)
                .isNull(Order::getPlatformShipNo)
                .set(Order::getDeliveryChannel, "PLATFORM"));
    }

    /** 平台发单失败回滚渠道：仅当仍是 PLATFORM 且未写入平台运单时回退 SELF */
    public int rollbackPlatform(Order order) {
        return orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getDeliveryChannel, "PLATFORM")
                .isNull(Order::getPlatformShipNo)
                .set(Order::getDeliveryChannel, "SELF"));
    }
}
