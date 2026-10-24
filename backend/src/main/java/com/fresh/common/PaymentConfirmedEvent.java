package com.fresh.common;

import java.io.Serializable;

/**
 * 支付确认事件（RocketMQ 消息体，JSON 序列化）。
 * 仅携带幂等处理所需的 userId + payNo，具体状态由消费者侧按 DB 当前态判定。
 */
public class PaymentConfirmedEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long userId;
    private String payNo;

    public PaymentConfirmedEvent() {
    }

    public PaymentConfirmedEvent(Long userId, String payNo) {
        this.userId = userId;
        this.payNo = payNo;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getPayNo() {
        return payNo;
    }

    public void setPayNo(String payNo) {
        this.payNo = payNo;
    }
}
