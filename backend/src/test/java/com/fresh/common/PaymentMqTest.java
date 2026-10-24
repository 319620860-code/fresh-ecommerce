package com.fresh.common;

import com.fresh.common.PaymentConfirmHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 支付确认消息化（建议 #2）相关单元测试：
 * 2) 本地发布器同步委托幂等核心；
 * 3) RocketMQ 发布器向正确 topic 发送事件（Fake 模板，无需真实 broker）；
 * 4) 消费者调用幂等核心（重复投递安全）；
 * 5) 事件可 JSON 序列化（RocketMQ 消息体）。
 *
 * 注：幂等核心 PaymentConfirmProcessor.processConfirmation 因内部使用 MyBatis-Plus
 * LambdaQueryWrapper（需实体元数据注册，纯单元测试无法构造），其幂等性由端到端/并发套件覆盖：
 *   tests/fix_verification_e2e.py（BUG-03 支付幂等）与 tests/concurrency_stress.py（20 并发销量仅 +1）。
 */
class PaymentMqTest {

    @Test
    void localPublisher_delegatesToProcessor() {
        PaymentConfirmHandler processor = mock(PaymentConfirmHandler.class);
        LocalPaymentEventPublisher publisher = new LocalPaymentEventPublisher(processor);
        publisher.publishConfirmed(1L, "P1");
        verify(processor, times(1)).processConfirmation(1L, "P1");
    }

    @Test
    void rocketMqPublisher_sendsToTopic() {
        FakeRocketMQTemplate tpl = new FakeRocketMQTemplate();
        RocketMqPaymentEventPublisher publisher = new RocketMqPaymentEventPublisher(tpl, "payment-confirm");
        publisher.publishConfirmed(7L, "PX");

        assertEquals(1, tpl.topics.size());
        assertEquals("payment-confirm", tpl.topics.get(0));
        assertEquals(7L, tpl.events.get(0).getUserId());
        assertEquals("PX", tpl.events.get(0).getPayNo());
    }

    @Test
    void consumer_callsProcessorIdempotently() {
        PaymentConfirmHandler processor = mock(PaymentConfirmHandler.class);
        PaymentConfirmConsumer consumer = new PaymentConfirmConsumer(processor);
        consumer.onMessage(new PaymentConfirmedEvent(3L, "PY"));
        verify(processor, times(1)).processConfirmation(3L, "PY");
    }

    @Test
    void event_serializesRoundTrip() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        String json = mapper.writeValueAsString(new PaymentConfirmedEvent(9L, "PZ"));
        PaymentConfirmedEvent back = mapper.readValue(json, PaymentConfirmedEvent.class);
        assertEquals(9L, back.getUserId());
        assertEquals("PZ", back.getPayNo());
    }

    /** 测试用 Fake：覆盖 syncSend 并记录，不触发任何 broker 连接（不调用 afterPropertiesSet）。 */
    static class FakeRocketMQTemplate extends RocketMQTemplate {
        final List<String> topics = new ArrayList<>();
        final List<PaymentConfirmedEvent> events = new ArrayList<>();

        @Override
        public SendResult syncSend(String destination, Object message) {
            topics.add(destination);
            events.add((PaymentConfirmedEvent) message);
            return null;
        }
    }
}
