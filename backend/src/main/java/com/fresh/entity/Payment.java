package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付单（支付宝为真实渠道，微信/云闪付为标注清楚的演示渠道）。
 */
@Data
@TableName("payment")
public class Payment {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 支付单号 */
    private String payNo;

    /** 订单组号（组支付单非空；组支付时 payNo 与 groupNo 相同，即 out_trade_no 用组号） */
    private String groupNo;

    /** 订单 order.id */
    private Long orderId;

    /** 支付/赔付归属用户 user.id */
    private Long userId;

    /** 支付渠道：ALIPAY-支付宝（真实） WECHAT-微信（演示） UNIONPAY-云闪付（演示）；MOCK 仅存在于历史数据 */
    private String channel;

    /** 支付金额 */
    private BigDecimal amount;

    /** 状态：PENDING-待支付 SUCCESS-成功 FAILED-失败 REFUNDED-已退款 */
    private String status;

    /** 是否模拟支付：1-是 0-真实渠道 */
    private Integer mock;

    /** 第三方交易号 */
    private String transactionId;

    /** 扫码支付二维码链接（模拟渠道为 mockpay:// 链接） */
    private String codeUrl;

    private LocalDateTime createdAt;

    /** 支付完成时间 */
    private LocalDateTime paidAt;

    /** 退款单号（与 order.refund_no 一致） */
    private String refundNo;

    /** 退款金额 */
    private BigDecimal refundAmount;

    /** 退款完成时间 */
    private LocalDateTime refundTime;
}
