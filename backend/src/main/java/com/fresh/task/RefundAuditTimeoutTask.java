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

    @Autowired
    private com.fresh.mapper.AfterSaleTicketMapper afterSaleTicketMapper;

    @Autowired
    private com.fresh.service.AfterSaleService afterSaleService;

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
     * @return 执行摘要：reminded=退款单催办数，autoApproved=退款单系统自动同意数，
     *         ticketReminded=售后工单催办数，ticketAutoApproved=售后工单系统自动同意数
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
        // 3. 售后工单同一口径：商家 24h 未处理先催办、48h 未处理由系统自动同意退款。
        //    工单创建时已把「请在 48 小时内处理（超时系统将自动同意退款）」写进给商家的通知，
        //    但此前只有退款单有兜底任务、售后工单没人扫，商家不处理用户就一直等着。
        int ticketReminded = 0;
        int ticketApproved = 0;
        try {
            List<com.fresh.entity.AfterSaleTicket> pending = afterSaleTicketMapper.selectList(
                    new LambdaQueryWrapper<com.fresh.entity.AfterSaleTicket>()
                            .eq(com.fresh.entity.AfterSaleTicket::getStatus, "PENDING")
                            .isNotNull(com.fresh.entity.AfterSaleTicket::getCreatedAt)
                            .orderByAsc(com.fresh.entity.AfterSaleTicket::getCreatedAt));
            for (com.fresh.entity.AfterSaleTicket t : pending) {
                LocalDateTime createdAt = t.getCreatedAt();
                try {
                    if (approveDeadline != null && createdAt.isBefore(approveDeadline)) {
                        // 复用商家人工审核内核（含 CAS 抢占 PENDING→REFUNDING 与原子退款），
                        // 以工单归属商家的身份执行，避免另写一份副本再次漂移
                        afterSaleService.handleByMerchant(t.getMerchantId(), t.getTicketNo(), "APPROVE",
                                "商家超时未处理，系统自动同意退款");
                        // 打上「系统自动同意」标记：商家端/平台端按 auto_approved 统计自动同意率，
                        // 不写就只剩处理备注里的一句话，工单列表里与商家人工同意无法区分
                        afterSaleTicketMapper.update(null,
                                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<com.fresh.entity.AfterSaleTicket>()
                                        .eq(com.fresh.entity.AfterSaleTicket::getId, t.getId())
                                        .set(com.fresh.entity.AfterSaleTicket::getAutoApproved, 1));
                        ticketApproved++;
                        log.info("售后工单超时，系统自动同意: ticketNo={}, createdAt={}", t.getTicketNo(), createdAt);
                    } else if (remindDeadline != null && createdAt.isBefore(remindDeadline)) {
                        Merchant m = t.getMerchantId() == null ? null : merchantMapper.selectById(t.getMerchantId());
                        if (m != null && m.getUserId() != null) {
                            long waited = Duration.between(createdAt, now).toHours();
                            notificationService.create(m.getUserId(), "AFTER_SALE", "售后工单即将超时自动同意",
                                    "工单 " + t.getTicketNo() + "（订单 " + t.getOrderNo() + "）已等待 " + waited
                                            + " 小时，距系统自动同意退款不足 "
                                            + Math.max(1, autoApproveHours - remindHours) + " 小时，请尽快处理",
                                    "AFTER_SALE_REMIND:" + t.getTicketNo(), "/merchant/orders");
                            ticketReminded++;
                        }
                    }
                } catch (Exception e) {
                    // 额度已赔满/订单已删等永久性失败：与镜像同一口径关单并向用户交代，
                    // 不能只 catch 掉——工单会永远挂在 PENDING，每轮重试每轮抛错，用户既拿不到钱也拿不到说法。
                    String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    why = why.length() > 60 ? why.substring(0, 60) : why;
                    afterSaleTicketMapper.update(null,
                            new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<com.fresh.entity.AfterSaleTicket>()
                                    .eq(com.fresh.entity.AfterSaleTicket::getId, t.getId())
                                    .set(com.fresh.entity.AfterSaleTicket::getStatus, "REJECTED")
                                    .set(com.fresh.entity.AfterSaleTicket::getHandledAt, now)
                                    .set(com.fresh.entity.AfterSaleTicket::getHandleRemark,
                                            "商家 48 小时未处理，系统自动关闭工单：" + why));
                    if (t.getUserId() != null) {
                        notificationService.create(t.getUserId(), "AFTER_SALE", "售后工单已自动关闭",
                                "工单 " + t.getTicketNo() + "：商家 48 小时内未处理，系统已自动关闭（" + why
                                        + "）。可联系平台客服或申请平台介入继续处理。",
                                "AFTER_SALE_AUTO:" + t.getTicketNo(), "/order/" + t.getOrderNo() + "?escalate=1");
                    }
                    log.warn("售后工单超时处置失败，已关单并向用户交代: ticketNo={}, err={}", t.getTicketNo(), why);
                }
            }
        } catch (Exception e) {
            log.warn("售后工单超时扫描失败: {}", e.getMessage());
        }
        summary.put("ticketReminded", ticketReminded);
        summary.put("ticketAutoApproved", ticketApproved);
        return summary;
    }
}
