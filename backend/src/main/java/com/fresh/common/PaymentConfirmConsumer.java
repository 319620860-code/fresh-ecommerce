package com.fresh.common;

import com.fresh.common.PaymentConfirmHandler;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 支付确认消费者：收到事件后调用幂等核心处理。
 * 因核心以 DB CAS 保证幂等，重复投递（MQ 至少一次语义）不会导致销量/订单双写。
 * 仅在 payment.mq.enabled=true 时注册为监听容器。
 */
@Component
@ConditionalOnProperty(value = "payment.mq.enabled", havingValue = "true")
@RocketMQMessageListener(
        topic = "${payment.mq.topic:payment-confirm}",
        consumerGroup = "${payment.mq.consumer-group:payment-confirm-consumer}")
public class PaymentConfirmConsumer implements RocketMQListener<PaymentConfirmedEvent> {

    private final PaymentConfirmHandler processor;

    public PaymentConfirmConsumer(PaymentConfirmHandler processor) {
        this.processor = processor;
    }

    @Override
    public void onMessage(PaymentConfirmedEvent event) {
        processor.processConfirmation(event.getUserId(), event.getPayNo());
    }
}
