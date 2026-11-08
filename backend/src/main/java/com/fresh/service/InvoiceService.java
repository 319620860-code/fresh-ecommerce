package com.fresh.service;

import com.fresh.dto.InvoiceForm;
import com.fresh.entity.Invoice;

import java.util.List;

/**
 * 电子发票（P3-3）。
 *
 * <p>状态机：APPLIED（已申请，待开票）→ ISSUED（已开票，生成发票号）→ CANCELLED（红冲/作废）；
 * APPLIED 也可直接 CANCELLED（驳回，无需开票号），用于资料有误或订单状态变化时释放重开槽位。
 * <b>一单一票</b>：同一订单同时只允许一张非 CANCELLED 的发票；订单发生退款时
 * （全额或部分）原票自动红冲，用户可按剩余金额重新申请。</p>
 *
 * <p>开票金额 = 实付 - 已退款，保证「票面金额不超过真实付款」这一税务底线。</p>
 */
public interface InvoiceService {

    /** 用户申请开票 */
    Invoice apply(Long userId, InvoiceForm form);

    /** 我的发票 */
    List<Invoice> listMine(Long userId);

    /** 按订单查有效发票（无则 null） */
    Invoice byOrderNo(Long userId, String orderNo);

    /** 管理端：按状态查全部发票 */
    List<Invoice> listAll(String status);

    /** 开票（APPLIED → ISSUED，生成发票号） */
    Invoice issue(Long invoiceId);

    /** 作废（ISSUED → CANCELLED 红冲；APPLIED → CANCELLED 驳回），需填写原因 */
    void cancel(Long invoiceId, String reason);
}
