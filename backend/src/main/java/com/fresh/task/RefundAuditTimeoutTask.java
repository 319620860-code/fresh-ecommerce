package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.ScheduledLocked;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.NotificationService;
import com.fresh.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 退款审核超时处置任务（P1-1，补齐售后链路最后一环）：
 * 定期扫描「已申请退款但商家长时间未审核」的订单——
 * <ul>
 *   <li>超过 {@code refund.audit.remind-hours}（默认 24h）：给商家发站内信催办
 *       （bizNo 唯一，重复扫描不会重复发）；</li>
 *   <li>超过 {@code refund.audit.auto-approve-hours}（默认 48h，&le;0 关闭）：
 *      系统按「超时未审核，自动同意」代商家审核，走与人工审核完全相同的
 *       {@link OrderService#auditRefund} 原子退款（CAS 幂等，防重复执行）。</li>
 * </ul>
 *
 * <p>与既有超时机制对齐：支付超时有 {@link OrderTimeoutTask}、履约超时有
 * {@link SlaAlertTask}，本任务补齐「售后审核超时」这一环，避免商家不作为时
 * 用户无限期等待且无任何通道。</p>
 */
@Component
public class RefundAuditTimeoutTask {

    private static final Logger log = LoggerFactory.getLogger(RefundAuditTimeoutTask.class);

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private OrderService orderService;

    @Autowired
    private NotificationService notificationService;

    /** 催办阈值（小时）：APPLIED 超过该时长给商家发站内信；<=0 关闭催办 */
    @Value("${refund.audit.remind-hours:24}")
    private long remindHours;

    /** 自动同意阈值（小时）：APPLIED 超过该时长系统自动同意退款；<=0 关闭（仅催办） */
    @Value("${refund.audit.auto-approve-hours:48}")
    private long autoApproveHours;

    /** 定时调度壳：每 5 分钟执行一轮，实际逻辑在 {@link #scan()}（管理端手动触发复用） */
    @Scheduled(fixedDelayString = "${refund.audit.scan-interval-ms:300000}", initialDelayString = "60000")
    @ScheduledLocked(key = "refund-audit-timeout", ttlSeconds = 240)
    public void scheduledScan() {
        scan();
    }

    /**
     * 执行一轮扫描（定时任务与管理端手动触发共用）。
     *
     * @return 执行摘要：reminded=催办商家数，autoApproved=系统自动同意数
     */
    public java.util.Map<String, Integer> scan() {
        java.util.Map<String, Integer> summary = new java.util.LinkedHashMap<>();
        summary.put("reminded", 0);
        summary.put("autoApproved", 0);
        if (remindHours <= 0 && autoApproveHours <= 0) {
            return summary; // 两项均关闭
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime remindDeadline = remindHours > 0 ? now.minusHours(remindHours) : null;
        LocalDateTime approveDeadline = autoApproveHours > 0 ? now.minusHours(autoApproveHours) : null;

        List<Order> applied = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getRefundStatus, "APPLIED")
                .isNotNull(Order::getRefundApplyTime)
                .orderByAsc(Order::getRefundApplyTime));

        for (Order order : applied) {
            try {
                LocalDateTime appliedAt = order.getRefundApplyTime();
                Merchant merchant = order.getMerchantId() == null ? null
                        : merchantMapper.selectById(order.getMerchantId());
                Long merchantUserId = merchant == null ? null : merchant.getUserId();

                // 1. 超时未审核且已达自动同意阈值 → 系统代审核（复用人工审核的原子退款）
                if (approveDeadline != null && appliedAt.isBefore(approveDeadline)) {
                    orderService.auditRefund(order.getMerchantId(), order.getOrderNo(), true,
                            "商家超时未审核，系统自动同意退款");
                    summary.put("autoApproved", summary.get("autoApproved") + 1);
                    log.info("退款审核超时，系统自动同意: orderNo={}, merchantId={}, appliedAt={}",
                            order.getOrderNo(), order.getMerchantId(), appliedAt);
                    continue;
                }

                // 2. 已达催办阈值 → 给商家发站内信（bizNo 唯一，天然幂等）
                if (remindDeadline != null && appliedAt.isBefore(remindDeadline) && merchantUserId != null) {
                    long waited = Duration.between(appliedAt, now).toHours();
                    notificationService.create(merchantUserId, "REFUND_AUDIT",
                            "退款审核催办",
                            "订单 " + order.getOrderNo() + " 的退款申请已等待 " + waited
                                    + " 小时，请尽快在商家后台审核处理",
                            "REFUND_REMIND:" + order.getOrderNo(), "/merchant/orders");
                    summary.put("reminded", summary.get("reminded") + 1);
                    log.info("退款审核催办: orderNo={}, merchantUserId={}, waitedHours={}",
                            order.getOrderNo(), merchantUserId, waited);
                }
            } catch (Exception e) {
                // 单个订单失败（如商家已删）不中断整轮扫描
                log.warn("退款审核超时处置失败（跳过该单）: orderNo={}, err={}",
                        order.getOrderNo(), e.getMessage());
            }
        }
        return summary;
    }
}
