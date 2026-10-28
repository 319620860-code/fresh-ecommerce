package com.fresh.service;

import com.fresh.dto.AfterSaleApplyForm;
import com.fresh.dto.AfterSaleTicketVO;

import java.util.List;
import java.util.Set;

/**
 * 售后工单服务（D1 售后极速赔与信任修复）。
 */
public interface AfterSaleService {

    /**
     * 提交售后工单。
     *
     * <p>低风险（凭证齐全、金额 ≤ 阈值、7 日频次/金额未超限）走极速赔自动通道：
     * 自动审核通过并原路退款；高风险或自动通道失败时转人工（PENDING），
     * 由商家处理，超时未处理由 RefundAuditTimeoutTask 兜底。</p>
     */
    AfterSaleTicketVO apply(Long userId, AfterSaleApplyForm form);

    /** 我的售后工单列表（按创建时间倒序） */
    List<AfterSaleTicketVO> myTickets(Long userId);

    /**
     * 商家处理售后工单：APPROVE-同意退款（复用 {@code OrderService#compensate} 精准赔付，
     * 不取消订单、不回补库存）/ REJECT-拒绝。仅 PENDING 可处理，CAS 抢占防重复退款，
     * 结果以站内信通知用户。
     */
    AfterSaleTicketVO handleByMerchant(Long merchantId, String ticketNo, String action, String remark);

    /** 订单下的售后工单（按创建时间倒序，商家端订单详情用） */
    List<AfterSaleTicketVO> ticketsOfOrder(Long orderId);

    /** 给定订单中仍有待处理（PENDING）工单的订单 id 集合（商家端列表标记用） */
    Set<Long> pendingOrderIds(List<Long> orderIds);
}
