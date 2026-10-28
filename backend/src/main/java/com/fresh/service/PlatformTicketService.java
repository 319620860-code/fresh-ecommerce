package com.fresh.service;

import com.fresh.dto.PlatformTicketCreateForm;
import com.fresh.dto.PlatformTicketHandleForm;
import com.fresh.dto.PlatformTicketVO;

import java.util.List;

/**
 * 平台介入工单服务：用户申诉 → 平台核实 → 先行退款 / 责令商家限时处理 / 驳回。
 *
 * <p>退款复用订单既有资金内核（全额取消订单、部分回补库存、赔付不取消订单），
 * 不在本服务里另造一套退款逻辑。</p>
 */
public interface PlatformTicketService {

    /** 用户发起介入（同一订单同时只允许一条处理中工单） */
    PlatformTicketVO create(Long userId, PlatformTicketCreateForm form);

    /** 我的工单（可按订单号过滤） */
    List<PlatformTicketVO> myTickets(Long userId, String orderNo);

    /** 平台工单列表（status 支持 ACTIVE / 具体状态） */
    List<PlatformTicketVO> adminList(String status, String orderNo);

    /** 平台处理：REFUND / URGE / REJECT */
    PlatformTicketVO handle(Long adminUserId, String ticketNo, PlatformTicketHandleForm form);
}
