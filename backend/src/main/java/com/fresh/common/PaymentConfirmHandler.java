package com.fresh.common;

import com.fresh.dto.PaymentVO;

/**
 * 支付确认幂等处理接口。
 * 由 {@link PaymentConfirmProcessor} 实现（DB CAS 保证幂等）；
 * 本地发布器与 RocketMQ 消费者均依赖此接口，便于单元测试以 mock 注入。
 */
public interface PaymentConfirmHandler {

    /** 幂等处理支付确认：校验 → 原子 CAS 抢占支付单 → 累加销量/日汇总 → 订单置已支付。 */
    PaymentVO processConfirmation(Long userId, String payNo);
}
