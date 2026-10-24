package com.fresh.service;

import com.fresh.dto.AfterSaleApplyForm;
import com.fresh.dto.AfterSaleTicketVO;

import java.util.List;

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
}
