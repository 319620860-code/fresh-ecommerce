package com.fresh.common;

/**
 * 支付确认事件发布器抽象。
 *
 * <p>默认实现 {@link LocalPaymentEventPublisher} 在进程内同步调用幂等核心，
 * 行为与改造前完全一致、零依赖；上云多实例时切换为 {@link RocketMqPaymentEventPublisher}，
 * 由 RocketMQ 消费者以「消费幂等」方式处理，避免跨实例行锁竞争。</p>
 */
public interface PaymentEventPublisher {

    /** 发布支付确认事件（userId 用于权限校验，payNo 用于幂等处理定位支付单）。 */
    void publishConfirmed(Long userId, String payNo);
}
