package com.fresh.common;

import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 可选发布器：将支付确认事件发往 RocketMQ，由 {@link PaymentConfirmConsumer} 以消费幂等方式处理。
 * 仅在 payment.mq.enabled=true 时启用（同时需配置 rocketmq.name-server）。
 */
@Component
@ConditionalOnProperty(value = "payment.mq.enabled", havingValue = "true")
public class RocketMqPaymentEventPublisher implements PaymentEventPublisher {

    private final RocketMQTemplate rocketMQTemplate;
    private final String topic;

    public RocketMqPaymentEventPublisher(RocketMQTemplate rocketMQTemplate,
                                         String topic) {
        this.rocketMQTemplate = rocketMQTemplate;
        this.topic = topic;
    }

    @Override
    public void publishConfirmed(Long userId, String payNo) {
        rocketMQTemplate.syncSend(topic, new PaymentConfirmedEvent(userId, payNo));
    }
}
