package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.entity.Order;
import com.fresh.entity.OrderRefund;
import com.fresh.entity.PlatformTicket;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.OrderRefundMapper;
import com.fresh.mapper.PlatformTicketMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 退款进度时间线（只读）：把退款单的状态字段还原成「申请 → 商家审核 → 退款到账」的节点列表，
 * 驳回且用户申请过平台介入时补「平台介入」节点。
 * 对标叮咚的 RefundProgressDetail：状态相同但只给用户看「到哪一步、下一步等谁」。
 */
@Service
public class RefundProgressService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderRefundMapper orderRefundMapper;
    @Autowired
    private PlatformTicketMapper platformTicketMapper;

    public Map<String, Object> progressForUser(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !Objects.equals(order.getUserId(), userId)) {
            throw new BizException("订单不存在");
        }
        OrderRefund refund = orderRefundMapper.selectOne(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getOrderId, order.getId())
                .orderByDesc(OrderRefund::getId).last("limit 1"));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNo", order.getOrderNo());
        if (refund == null) {
            data.put("hasRefund", false);
            data.put("status", "NONE");
            data.put("statusText", "无退款申请");
            data.put("timeline", new ArrayList<>());
            return data;
        }

        List<Map<String, Object>> timeline = new ArrayList<>();
        timeline.add(node("APPLY", "提交退款申请", fmt(refund.getApplyTime()),
                joinDetail(refund.getKind(), refund.getAmount(), refund.getReason()), "DONE"));

        String status = refund.getStatus() == null ? "APPLIED" : refund.getStatus();
        if ("APPLIED".equals(status)) {
            timeline.add(node("AUDIT", "商家审核", null, "等待商家审核，通常 24 小时内处理", "PENDING"));
            timeline.add(node("REFUND", "退款到账", null, "审核通过后原路退回", "PENDING"));
        } else if ("REJECTED".equals(status)) {
            String remark = refund.getAuditRemark() == null || refund.getAuditRemark().isEmpty()
                    ? "商家未填写原因" : refund.getAuditRemark();
            timeline.add(node("AUDIT", "商家审核", fmt(refund.getAuditTime()), "驳回：" + remark, "REJECTED"));
            PlatformTicket ticket = platformTicketMapper.selectOne(new LambdaQueryWrapper<PlatformTicket>()
                    .eq(PlatformTicket::getOrderId, order.getId())
                    .eq(PlatformTicket::getUserId, userId)
                    .orderByDesc(PlatformTicket::getId).last("limit 1"));
            if (ticket != null) {
                String tState = "RESOLVED_REFUND".equals(ticket.getStatus()) ? "DONE"
                        : "REJECTED".equals(ticket.getStatus()) ? "REJECTED"
                        : "PROCESSING".equals(ticket.getStatus()) ? "PENDING" : "DONE";
                timeline.add(node("PLATFORM", "平台介入",
                        fmt(ticket.getHandledAt() != null ? ticket.getHandledAt() : ticket.getCreatedAt()),
                        "工单 " + ticket.getTicketNo() + "："
                                + (ticket.getHandleRemark() == null || ticket.getHandleRemark().isEmpty()
                                ? statusTextOfTicket(ticket.getStatus()) : ticket.getHandleRemark()),
                        tState));
            } else {
                timeline.add(node("REFUND", "退款到账", null, "如对商家审核结果有异议，可申请平台介入", "PENDING"));
            }
        } else {
            timeline.add(node("AUDIT", "商家审核", fmt(refund.getAuditTime()),
                    refund.getAuditRemark() == null || refund.getAuditRemark().isEmpty()
                            ? "审核通过" : "审核通过：" + refund.getAuditRemark(), "DONE"));
            boolean refunded = "REFUNDED".equals(status);
            timeline.add(node("REFUND", "退款到账", fmt(refund.getRefundTime()),
                    refunded ? "退款已完成，原路退回" : "退款处理中", refunded ? "DONE" : "PENDING"));
        }

        data.put("hasRefund", true);
        data.put("refundNo", refund.getRefundNo());
        data.put("kind", refund.getKind());
        data.put("amount", refund.getAmount());
        data.put("status", status);
        data.put("statusText", statusText(status));
        data.put("timeline", timeline);
        return data;
    }

    private static Map<String, Object> node(String key, String title, String time, String detail, String state) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("key", key);
        n.put("title", title);
        n.put("time", time);
        n.put("detail", detail);
        n.put("state", state);
        return n;
    }

    private static String fmt(java.time.LocalDateTime t) {
        return t == null ? null : t.format(TS);
    }

    private static String joinDetail(String kind, java.math.BigDecimal amount, String reason) {
        StringBuilder sb = new StringBuilder();
        sb.append("FULL".equals(kind) ? "整单退款" : "部分退款");
        if (amount != null) {
            sb.append(" ¥").append(amount);
        }
        if (reason != null && !reason.isEmpty()) {
            sb.append("，原因：").append(reason);
        }
        return sb.toString();
    }

    private static String statusText(String status) {
        switch (status) {
            case "APPLIED":
                return "等待商家审核";
            case "APPROVED":
                return "审核通过，退款处理中";
            case "REFUNDED":
                return "退款已完成";
            case "REJECTED":
                return "商家已驳回";
            default:
                return status;
        }
    }

    private static String statusTextOfTicket(String status) {
        if (status == null) {
            return "处理中";
        }
        switch (status) {
            case "PENDING":
                return "平台已受理，等待处理";
            case "PROCESSING":
                return "平台处理中";
            case "RESOLVED_REFUND":
                return "平台已判定退款";
            case "REJECTED":
                return "平台未支持本次申请";
            default:
                return status;
        }
    }
}
