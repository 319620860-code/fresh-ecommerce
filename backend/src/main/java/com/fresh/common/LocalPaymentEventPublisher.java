package com.fresh.common;

import com.fresh.common.PaymentConfirmHandler;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 默认发布器：进程内同步调用幂等核心，行为与改造前完全一致，零依赖。
 * 仅在 payment.mq.enabled != true 时启用（默认）。
 */
@Component
@ConditionalOnProperty(value = "payment.mq.enabled", havingValue = "false", matchIfMissing = true)
public class LocalPaymentEventPublisher implements PaymentEventPublisher {

    private final PaymentConfirmHandler processor;

    public LocalPaymentEventPublisher(PaymentConfirmHandler processor) {
        this.processor = processor;
    }

    @Override
    public void publishConfirmed(Long userId, String payNo) {
        processor.processConfirmation(userId, payNo);
    }
}
