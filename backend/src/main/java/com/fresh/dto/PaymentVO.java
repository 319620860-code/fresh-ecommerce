package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付单 VO（mock 渠道返回 codeUrl 供前端展示模拟扫码）。
 */
@Data
public class PaymentVO {

    private Long id;

    private String payNo;

    private Long orderId;

    private String orderNo;

    private String channel;

    private BigDecimal amount;

    private String status;

    /** 是否模拟支付 */
    private Integer mock;

    private String transactionId;

    /** 模拟渠道二维码链接 */
    private String codeUrl;

    /** 支付宝网页支付表单 HTML（前端渲染并提交，不是 URL） */
    private String paymentHtml;

    /** 微信 H5 支付跳转链接（WECHAT_H5 真实渠道时返回） */
    private String mwebUrl;

    private LocalDateTime createdAt;

    private LocalDateTime paidAt;

    /** 退款单号（与 order.refund_no 一致，REFUNDED 时有值） */
    private String refundNo;

    /** 退款金额（REFUNDED 时有值） */
    private BigDecimal refundAmount;

    /** 退款完成时间（REFUNDED 时有值） */
    private LocalDateTime refundTime;
}
