package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.common.PaymentEventPublisher;
import com.fresh.dto.PaymentVO;
import com.fresh.entity.Order;
import com.fresh.entity.Payment;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.service.OrderService;
import com.fresh.service.PaymentService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentServiceImpl implements PaymentService {

    @Autowired
    private PaymentMapper paymentMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderService orderService;
    @Autowired
    private PaymentEventPublisher paymentEventPublisher;

    @Override
    @Transactional
    public PaymentVO create(Long userId, Long orderId) {
        Order order = orderMapper.selectById(orderId);
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("订单不存在");
        }
        if (!"CREATED".equals(order.getStatus())) {
            throw new BizException("订单当前状态不可支付");
        }
        // 复用已有的待支付单，避免重复支付单
        Payment exist = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, orderId)
                .eq(Payment::getStatus, "PENDING")
                .last("limit 1"));
        if (exist != null) {
            return PaymentConfirmProcessor.toVO(exist, order.getOrderNo());
        }

        Payment payment = new Payment();
        payment.setPayNo(PaymentConfirmProcessor.generatePayNo());
        payment.setOrderId(order.getId());
        payment.setChannel("MOCK");
        payment.setAmount(order.getPayAmount());
        payment.setStatus("PENDING");
        payment.setMock(1);
        payment.setCodeUrl("mockpay://pay/" + payment.getPayNo());
        paymentMapper.insert(payment);
        return PaymentConfirmProcessor.toVO(payment, order.getOrderNo());
    }

    @Override
    public PaymentVO confirmMock(Long userId, String payNo) {
        // 路由到支付事件发布器：默认本地同步处理（行为与改造前一致）；
        // 若 payment.mq.enabled=true，则由 RocketMQ 消费者异步以消费幂等方式处理。
        paymentEventPublisher.publishConfirmed(userId, payNo);
        // 本地模式：发布器已同步完成，此处查到即为 SUCCESS；
        // MQ 模式：返回受理态，由消费端异步置成功（客户端轮询状态即可）。
        return getByPayNo(userId, payNo);
    }

    @Override
    public PaymentVO getByPayNo(Long userId, String payNo) {
        Payment payment = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, payNo).last("limit 1"));
        if (payment == null) {
            throw new BizException("支付单不存在");
        }
        Order order = orderMapper.selectById(payment.getOrderId());
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("支付单不存在");
        }
        return PaymentConfirmProcessor.toVO(payment, order.getOrderNo());
    }
}
