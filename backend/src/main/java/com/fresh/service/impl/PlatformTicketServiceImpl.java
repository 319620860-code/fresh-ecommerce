package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.PlatformTicketCreateForm;
import com.fresh.dto.PlatformTicketHandleForm;
import com.fresh.dto.PlatformTicketVO;
import com.fresh.entity.AfterSaleTicket;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderRefund;
import com.fresh.entity.Payment;
import com.fresh.entity.PlatformTicket;
import com.fresh.entity.User;
import com.fresh.mapper.AfterSaleTicketMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.OrderRefundMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.PlatformTicketMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.NotificationService;
import com.fresh.service.OrderService;
import com.fresh.service.PlatformTicketService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 平台介入工单实现。
 *
 * <p>金额口径：差额/运费/已驳回退款均由服务端按订单快照核算，前端只表达「想申诉什么」。
 * 退款动作复用 {@link OrderService#platformApproveRefund}（商家驳回的退款单重新执行）
 * 与 {@link OrderService#compensate}（精准赔付，不取消订单）。</p>
 */
@Service
public class PlatformTicketServiceImpl implements PlatformTicketService {

    private static final List<String> PAID_STATUSES = Arrays.asList("PAID", "SHIPPED", "DELIVERED", "COMPLETED");
    private static final List<String> ACTIVE_STATUSES = Arrays.asList("PENDING", "PROCESSING");
    private static final Map<String, String> TYPE_TEXT = Map.of(
            "DELAY", "配送严重超时",
            "REFUND_REJECTED", "商家拒绝退款",
            "AFTERSALE_REJECTED", "售后被拒",
            "OTHER", "其他问题"
    );
    private static final Map<String, String> STATUS_TEXT = Map.of(
            "PENDING", "待平台处理",
            "PROCESSING", "已责令商家处理",
            "RESOLVED_REFUND", "平台已退款",
            "REJECTED", "平台驳回",
            "CLOSED", "已关闭"
    );
    private static final Map<String, String> SOURCE_TEXT = Map.of(
            "USER_APPLY", "用户申请",
            "SYSTEM_DETECTED", "系统识别"
    );
    private static final Map<String, String> ORDER_STATUS_TEXT = Map.of(
            "CREATED", "待支付",
            "PAID", "待发货",
            "SHIPPED", "配送中",
            "DELIVERED", "已送达",
            "COMPLETED", "已完成",
            "CANCELLED", "已取消"
    );
    private static final int SEVERE_DELAY_MINUTES = 60;
    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    @Autowired
    private PlatformTicketMapper platformTicketMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderRefundMapper orderRefundMapper;
    @Autowired
    private AfterSaleTicketMapper afterSaleTicketMapper;
    @Autowired
    private PaymentMapper paymentMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private NotificationService notificationService;
    @Autowired
    private OrderService orderService;

    @Override
    @Transactional
    public PlatformTicketVO create(Long userId, PlatformTicketCreateForm form) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, form.getOrderNo())
                .eq(Order::getUserId, userId)
                .last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        if (!PAID_STATUSES.contains(order.getStatus())) {
            throw new BizException("仅已支付订单可申请平台介入，未支付订单请直接取消");
        }
        Long running = platformTicketMapper.selectCount(new LambdaQueryWrapper<PlatformTicket>()
                .eq(PlatformTicket::getOrderId, order.getId())
                .in(PlatformTicket::getStatus, ACTIVE_STATUSES));
        if (running != null && running > 0) {
            throw new BizException("该订单已有处理中的平台工单，请勿重复提交");
        }
        String reason = form.getReason() == null ? "" : form.getReason().trim();
        if (reason.length() < 10) {
            throw new BizException("请补充问题描述（至少 10 个字），便于平台核实");
        }
        if (form.getContactPhone() != null && !form.getContactPhone().isBlank()
                && !form.getContactPhone().trim().matches("^1\\d{10}$")) {
            throw new BizException("联系电话格式不正确");
        }

        String detected = detectType(order);
        String requested = form.getType() == null ? "" : form.getType().trim().toUpperCase();
        if (!requested.isEmpty() && !TYPE_TEXT.containsKey(requested)) {
            throw new BizException("无效的介入类型");
        }
        String type = requested.isEmpty() ? detected : requested;
        verifyType(order, type);

        BigDecimal refundAmount = BigDecimal.ZERO;
        if ("REFUND_REJECTED".equals(type)) {
            OrderRefund refund = latestRejectedRefund(order);
            refundAmount = remainingRefundable(order).min(nz(refund.getAmount()));
        } else if ("AFTERSALE_REJECTED".equals(type)) {
            AfterSaleTicket ticket = latestRejectedAftersale(order);
            BigDecimal wanted = ticket.getRefundDiff() != null ? ticket.getRefundDiff() : nz(ticket.getApplyAmount());
            refundAmount = remainingRefundable(order).min(wanted);
        } else if ("DELAY".equals(type)) {
            BigDecimal freight = order.getFreightAmount() == null ? BigDecimal.ZERO : order.getFreightAmount();
            refundAmount = remainingRefundable(order).min(freight.max(new BigDecimal("5.00")));
        }

        LocalDateTime now = LocalDateTime.now();
        PlatformTicket ticket = new PlatformTicket();
        ticket.setTicketNo("PT" + now.format(NO_FMT) + randomSuffix());
        ticket.setOrderId(order.getId());
        ticket.setOrderNo(order.getOrderNo());
        ticket.setUserId(userId);
        ticket.setMerchantId(order.getMerchantId());
        ticket.setType(type);
        ticket.setSource(requested.isEmpty() ? "SYSTEM_DETECTED" : "USER_APPLY");
        ticket.setReason(reason);
        ticket.setContactPhone(form.getContactPhone() != null && !form.getContactPhone().isBlank()
                ? form.getContactPhone().trim() : order.getReceiverPhone());
        ticket.setStatus("PENDING");
        ticket.setRefundAmount(refundAmount.max(BigDecimal.ZERO));
        ticket.setDelayMinutes((int) delayMinutes(order));
        ticket.setSlaDeadline(now.plusHours(24));
        ticket.setCreatedAt(now);
        platformTicketMapper.insert(ticket);

        notificationService.create(userId, "ORDER", "平台已受理你的介入申请",
                "订单 " + order.getOrderNo() + " 的「" + TYPE_TEXT.get(type) + "」介入工单 "
                        + ticket.getTicketNo() + " 已受理，平台将在 24 小时内核实处理，结果会在此通知。",
                "PLATFORM_TICKET:" + ticket.getTicketNo(), "/order/" + order.getOrderNo());
        notifyMerchant(order, ticket, "平台介入提醒",
                "订单 " + order.getOrderNo() + " 用户申请平台介入（" + TYPE_TEXT.get(type) + "）：" + reason
                        + "。请配合平台核实，平台最长 24 小时内会作出处理。", "CREATE");
        return toVO(ticket, false);
    }

    @Override
    public List<PlatformTicketVO> myTickets(Long userId, String orderNo) {
        LambdaQueryWrapper<PlatformTicket> qw = new LambdaQueryWrapper<PlatformTicket>()
                .eq(PlatformTicket::getUserId, userId)
                .orderByDesc(PlatformTicket::getCreatedAt)
                .last("limit 200");
        if (orderNo != null && !orderNo.isBlank()) {
            qw.eq(PlatformTicket::getOrderNo, orderNo.trim());
        }
        List<PlatformTicket> list = platformTicketMapper.selectList(qw);
        return list.stream().map(t -> toVO(t, false)).toList();
    }

    @Override
    public List<PlatformTicketVO> adminList(String status, String orderNo) {
        LambdaQueryWrapper<PlatformTicket> qw = new LambdaQueryWrapper<>();
        if (status != null && !status.isBlank()) {
            if ("ACTIVE".equalsIgnoreCase(status)) {
                qw.in(PlatformTicket::getStatus, ACTIVE_STATUSES);
            } else {
                qw.eq(PlatformTicket::getStatus, status.toUpperCase());
            }
        }
        if (orderNo != null && !orderNo.isBlank()) {
            qw.eq(PlatformTicket::getOrderNo, orderNo.trim());
        }
        qw.orderByDesc(PlatformTicket::getCreatedAt).last("limit 200");
        return platformTicketMapper.selectList(qw).stream().map(t -> toVO(t, true)).toList();
    }

    @Override
    @Transactional
    public PlatformTicketVO handle(Long adminUserId, String ticketNo, PlatformTicketHandleForm form) {
        PlatformTicket ticket = platformTicketMapper.selectOne(new LambdaQueryWrapper<PlatformTicket>()
                .eq(PlatformTicket::getTicketNo, ticketNo).last("limit 1"));
        if (ticket == null) {
            throw new BizException("工单不存在");
        }
        if (!ACTIVE_STATUSES.contains(ticket.getStatus())) {
            throw new BizException("该工单已处理完成，请勿重复操作");
        }
        Order order = orderMapper.selectById(ticket.getOrderId());
        if (order == null) {
            throw new BizException("关联订单不存在");
        }
        // 抢占：同一工单只允许一个管理员处理（成功退款后事务提交前状态不会回退）
        int claimed = platformTicketMapper.update(null, new LambdaUpdateWrapper<PlatformTicket>()
                .eq(PlatformTicket::getId, ticket.getId())
                .in(PlatformTicket::getStatus, ACTIVE_STATUSES)
                .set(PlatformTicket::getStatus, "PROCESSING"));
        if (claimed == 0) {
            throw new BizException("工单状态已变更，请刷新后重试");
        }
        String action = form.getAction() == null ? "" : form.getAction().trim().toUpperCase();
        String remark = form.getRemark() == null ? "" : form.getRemark().trim();
        String opName = operatorName(adminUserId);
        LocalDateTime now = LocalDateTime.now();

        if ("URGE".equals(action)) {
            if (remark.length() < 2) {
                throw new BizException("请填写责令商家处理的说明");
            }
            ticket.setStatus("PROCESSING");
            ticket.setHandleRemark(remark);
            ticket.setHandledBy(opName);
            ticket.setUrgedAt(now);
            ticket.setSlaDeadline(now.plusHours(24));
            platformTicketMapper.updateById(ticket);
            notificationService.create(ticket.getUserId(), "ORDER", "平台已责令商家限时处理",
                    "订单 " + order.getOrderNo() + " 的介入工单 " + ticket.getTicketNo()
                            + "：平台已责令商家在 24 小时内处理，逾期平台将直接介入。",
                    "PLATFORM_URGE:" + ticket.getTicketNo(), "/order/" + order.getOrderNo());
            notifyMerchant(order, ticket, "平台责令限时处理",
                    "订单 " + order.getOrderNo() + " 的介入工单 " + ticket.getTicketNo()
                            + " 已被平台责令处理：" + remark + "。请在 24 小时内联系用户并给出处理结果，逾期平台将直接判退。", "URGE");
            return toVO(ticket, true);
        }

        if ("REJECT".equals(action)) {
            if (remark.length() < 4) {
                throw new BizException("驳回介入必须填写理由（至少 4 个字）");
            }
            ticket.setStatus("REJECTED");
            ticket.setHandleRemark(remark);
            ticket.setHandledBy(opName);
            ticket.setHandledAt(now);
            platformTicketMapper.updateById(ticket);
            notificationService.create(ticket.getUserId(), "ORDER", "平台介入结果：未支持本次申请",
                    "订单 " + order.getOrderNo() + " 的介入工单 " + ticket.getTicketNo()
                            + " 经平台核实：" + remark + "。如仍有异议，可补充证据后再次联系我们。",
                    "PLATFORM_RESULT:" + ticket.getTicketNo(), "/order/" + order.getOrderNo());
            return toVO(ticket, true);
        }

        if (!"REFUND".equals(action)) {
            throw new BizException("无效的处理动作");
        }

        String refundNo;
        BigDecimal amount;
        if ("REFUND_REJECTED".equals(ticket.getType())) {
            if (!"REJECTED".equals(order.getRefundStatus())) {
                throw new BizException("订单退款状态已变化（用户可能已重新申请），请刷新后重新核实");
            }
            OrderRefund refund = latestRejectedRefund(order);
            if (refund == null) {
                throw new BizException("原退款单已不存在或状态已变更，无法执行退款");
            }
            BigDecimal remaining = remainingRefundable(order);
            if (remaining.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BizException("该订单已无可退金额");
            }
            if (nz(refund.getAmount()).compareTo(remaining) > 0) {
                throw new BizException("该退款金额已超出剩余可退额度（¥" + remaining + "），请改为责令商家处理");
            }
            refundNo = orderService.platformApproveRefund(order.getOrderNo(), refund.getRefundNo(),
                    remark.isEmpty() ? "平台介入判定商家退款" : remark);
            amount = nz(refund.getAmount());
        } else if ("AFTERSALE_REJECTED".equals(ticket.getType())) {
            AfterSaleTicket aftersale = latestRejectedAftersale(order);
            BigDecimal wanted = aftersale == null ? BigDecimal.ZERO
                    : (aftersale.getRefundDiff() != null ? aftersale.getRefundDiff() : nz(aftersale.getApplyAmount()));
            if (wanted.compareTo(BigDecimal.ZERO) <= 0 && form.getRefundAmount() != null) {
                wanted = form.getRefundAmount();
            }
            amount = wanted.min(remainingRefundable(order));
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BizException("该售后工单未核算出可退金额，请驳回并引导用户补充凭证");
            }
            refundNo = orderService.compensate(order.getUserId(), order.getOrderNo(),
                    remark.isEmpty() ? "平台介入判定售后赔付" : remark, amount);
            if (aftersale != null) {
                aftersale.setStatus("REFUNDED");
                aftersale.setRefundNo(refundNo);
                aftersale.setHandleRemark("平台介入：" + (remark.isEmpty() ? "商家处理不当，平台判定退款" : remark));
                aftersale.setHandledAt(now);
                afterSaleTicketMapper.updateById(aftersale);
            }
        } else {
            BigDecimal remaining = remainingRefundable(order);
            BigDecimal wanted = nz(ticket.getRefundAmount()).compareTo(BigDecimal.ZERO) > 0
                    ? nz(ticket.getRefundAmount()) : nz(form.getRefundAmount());
            if (wanted.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BizException("该工单未核算出可退金额，请填写本次退款金额");
            }
            if (wanted.compareTo(remaining) > 0) {
                throw new BizException("退款金额超出剩余可退额度（¥" + remaining + "）");
            }
            amount = wanted;
            refundNo = orderService.compensate(order.getUserId(), order.getOrderNo(),
                    remark.isEmpty() ? "平台介入判定赔付" : remark, amount);
        }

        ticket.setStatus("RESOLVED_REFUND");
        ticket.setRefundNo(refundNo);
        ticket.setRefundAmount(amount);
        ticket.setHandleRemark(remark.isEmpty() ? "平台介入后已退款" : remark);
        ticket.setHandledBy(opName);
        ticket.setHandledAt(now);
        platformTicketMapper.updateById(ticket);
        notificationService.create(ticket.getUserId(), "ORDER", "平台介入处理完成：已退款",
                "订单 " + order.getOrderNo() + " 的介入工单 " + ticket.getTicketNo()
                        + " 已由平台处理，退款 ¥" + amount.toPlainString() + " 已原路退回（退款单号 " + refundNo + "）。",
                "PLATFORM_RESULT:" + ticket.getTicketNo(), "/order/" + order.getOrderNo());
        notifyMerchant(order, ticket, "平台介入处理完成",
                "订单 " + order.getOrderNo() + " 的介入工单 " + ticket.getTicketNo()
                        + " 平台已判定退款 ¥" + amount.toPlainString() + "，处理说明：" + ticket.getHandleRemark() + "。", "RESULT");
        return toVO(ticket, true);
    }

    // ------------------------------------------------------------------
    // 事实识别与金额核算
    // ------------------------------------------------------------------

    private String detectType(Order order) {
        if (latestRejectedRefund(order) != null) {
            return "REFUND_REJECTED";
        }
        if (latestRejectedAftersale(order) != null) {
            return "AFTERSALE_REJECTED";
        }
        if (delayMinutes(order) >= SEVERE_DELAY_MINUTES) {
            return "DELAY";
        }
        return "OTHER";
    }

    private void verifyType(Order order, String type) {
        switch (type) {
            case "DELAY" -> {
                if (delayMinutes(order) < SEVERE_DELAY_MINUTES) {
                    throw new BizException("当前订单未达到严重超时（≥" + SEVERE_DELAY_MINUTES
                            + " 分钟）标准，如有其他问题请选择「其他问题」");
                }
            }
            case "REFUND_REJECTED" -> {
                if (latestRejectedRefund(order) == null || !"REJECTED".equals(order.getRefundStatus())) {
                    throw new BizException("当前订单没有处于「商家已驳回」状态的退款申请（如已重新申请，请等待商家审核）");
                }
            }
            case "AFTERSALE_REJECTED" -> {
                if (latestRejectedAftersale(order) == null) {
                    throw new BizException("当前订单没有已被商家拒绝的售后工单");
                }
            }
            case "OTHER" -> {
                // 其他问题无需事实校验，由平台人工核实
            }
            default -> throw new BizException("无效的介入类型");
        }
    }

    private long delayMinutes(Order order) {
        if (order.getExpectedArrivalTime() == null) {
            return 0;
        }
        LocalDateTime end = order.getReceiveTime() != null ? order.getReceiveTime() : LocalDateTime.now();
        return Math.max(0, Duration.between(order.getExpectedArrivalTime(), end).toMinutes());
    }

    private OrderRefund latestRejectedRefund(Order order) {
        return orderRefundMapper.selectOne(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getOrderId, order.getId())
                .eq(OrderRefund::getStatus, "REJECTED")
                .orderByDesc(OrderRefund::getId)
                .last("limit 1"));
    }

    private AfterSaleTicket latestRejectedAftersale(Order order) {
        return afterSaleTicketMapper.selectOne(new LambdaQueryWrapper<AfterSaleTicket>()
                .eq(AfterSaleTicket::getOrderId, order.getId())
                .eq(AfterSaleTicket::getStatus, "REJECTED")
                .orderByDesc(AfterSaleTicket::getCreatedAt)
                .last("limit 1"));
    }

    /** 剩余可退/可赔：实付 − 已部分退款 − 已精准赔付 */
    private BigDecimal remainingRefundable(Order order) {
        BigDecimal pay = nz(order.getPayAmount());
        BigDecimal partial = nz(order.getPartialRefundAmount());
        List<Payment> compensations = paymentMapper.selectList(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .likeRight(Payment::getPayNo, "COMP"));
        BigDecimal compensated = compensations.stream()
                .map(p -> nz(p.getAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return pay.subtract(partial).subtract(compensated).max(BigDecimal.ZERO);
    }

    private BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private String randomSuffix() {
        return String.format("%04d", ThreadLocalRandom.current().nextInt(10000));
    }

    private String operatorName(Long adminUserId) {
        User admin = userMapper.selectById(adminUserId);
        if (admin == null) {
            return "管理员" + adminUserId;
        }
        return admin.getNickname() != null && !admin.getNickname().isBlank()
                ? admin.getNickname() : admin.getUsername();
    }

    private String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone == null ? "" : phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private void notifyMerchant(Order order, PlatformTicket ticket, String title, String content, String event) {
        Merchant merchant = merchantMapper.selectById(order.getMerchantId());
        if (merchant == null || merchant.getUserId() == null) {
            return;
        }
        // bizNo 按事件区分，否则通知幂等会吞掉后续的责令/结果通知
        notificationService.create(merchant.getUserId(), "ORDER", title, content,
                "PLATFORM_TICKET_M:" + ticket.getTicketNo() + ":" + event,
                "/merchant/orders?orderNo=" + order.getOrderNo());
    }

    private PlatformTicketVO toVO(PlatformTicket t, boolean admin) {
        PlatformTicketVO vo = new PlatformTicketVO();
        vo.setId(t.getId());
        vo.setTicketNo(t.getTicketNo());
        vo.setOrderNo(t.getOrderNo());
        vo.setType(t.getType());
        vo.setTypeText(TYPE_TEXT.getOrDefault(t.getType(), t.getType()));
        vo.setStatus(t.getStatus());
        vo.setStatusText(STATUS_TEXT.getOrDefault(t.getStatus(), t.getStatus()));
        vo.setSource(t.getSource());
        vo.setSourceText(SOURCE_TEXT.getOrDefault(t.getSource(), t.getSource()));
        vo.setReason(t.getReason());
        vo.setRefundAmount(t.getRefundAmount());
        vo.setRefundNo(t.getRefundNo());
        vo.setHandleRemark(t.getHandleRemark());
        vo.setDelayMinutes(t.getDelayMinutes());
        vo.setSlaDeadline(t.getSlaDeadline());
        vo.setCreatedAt(t.getCreatedAt());
        vo.setHandledAt(t.getHandledAt());
        boolean active = ACTIVE_STATUSES.contains(t.getStatus());
        vo.setActive(active);
        vo.setHandledBy(t.getHandledBy());
        if (!admin) {
            return vo;
        }
        Order order = orderMapper.selectById(t.getOrderId());
        User user = userMapper.selectById(t.getUserId());
        Merchant merchant = merchantMapper.selectById(t.getMerchantId());
        vo.setUserId(t.getUserId());
        vo.setUserName(user == null ? "" : (user.getNickname() != null && !user.getNickname().isBlank()
                ? user.getNickname() : user.getUsername()));
        vo.setUserPhone(user == null ? "" : maskPhone(user.getPhone()));
        vo.setMerchantId(t.getMerchantId());
        vo.setMerchantName(merchant == null ? "" : merchant.getShopName());
        if (order != null) {
            vo.setOrderStatus(order.getStatus());
            String st = order.getStatus();
            // 不可变表（Map.of）查 null 键会直接 NPE，历史订单状态为空时不得打挂工单列表
            vo.setOrderStatusText(st == null ? "未知" : ORDER_STATUS_TEXT.getOrDefault(st, st));
            vo.setOrderPayAmount(order.getPayAmount());
            vo.setReceiverName(order.getReceiverName());
            vo.setReceiverPhone(maskPhone(order.getReceiverPhone()));
        }
        LocalDateTime deadline = t.getSlaDeadline();
        vo.setOverdue(active && deadline != null && deadline.isBefore(LocalDateTime.now()));
        if (t.getCreatedAt() != null) {
            vo.setAgeMinutes(Math.max(0, Duration.between(t.getCreatedAt(), LocalDateTime.now()).toMinutes()));
        }
        return vo;
    }
}
