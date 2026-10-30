package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 支付宝异步通知幂等事件（notify_id 唯一）。 */
@Data
@TableName("payment_notify_event")
public class PaymentNotifyEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 支付宝通知唯一 id（唯一键，幂等） */
    private String notifyId;

    /** 支付宝交易号 */
    private String tradeNo;

    /** 商户订单号（= payment.pay_no） */
    private String outTradeNo;

    private String tradeStatus;

    private String appId;

    /** 脱敏后的通知参数 JSON（不含 sign） */
    private String rawParams;

    private LocalDateTime createdAt;
}
