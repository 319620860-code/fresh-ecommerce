package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.Order;
import com.fresh.entity.Payment;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 赔付天花板的单源口径：实付 - Σ payment.refund_amount。
 * 整单退款只写支付流水的退款额与订单 refundAmount，不写 partialRefundAmount/compensateAmount，
 * 天花板若只看这两个订单字段，全额退款之后仍能再赔一笔（镜像侧已实证超退，Java 侧固化同一判据）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderCompensableRemainingTest {

    @Mock private OrderMapper orderMapper;
    @Mock private PaymentMapper paymentMapper;

    private OrderServiceImpl service;
    private RefundService refundService;

    @BeforeEach
    void setUp() throws Exception {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Payment.class);
        refundService = new RefundService();
        injectRefund("orderMapper", orderMapper);
        injectRefund("paymentMapper", paymentMapper);
        service = new OrderServiceImpl();
        inject("orderMapper", orderMapper);
        inject("paymentMapper", paymentMapper);
        inject("refundService", refundService);
    }

    private void inject(String name, Object value) throws Exception {
        Field f = OrderServiceImpl.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(service, value);
    }

    private void injectRefund(String name, Object value) throws Exception {
        Field f = RefundService.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(refundService, value);
    }

    private Order order(String payAmount) {
        Order o = new Order();
        o.setId(1L);
        o.setOrderNo("F20261101000001");
        o.setUserId(9L);
        o.setPayAmount(new BigDecimal(payAmount));
        return o;
    }

    private Payment payment(String refundAmount) {
        Payment p = new Payment();
        p.setOrderId(1L);
        p.setStatus("SUCCESS");
        p.setRefundAmount(new BigDecimal(refundAmount));
        return p;
    }

    @Test
    @DisplayName("全额退款之后剩余额度为 0（不是仍按实付算满）")
    void fullRefundIsVisibleToCeiling() {
        when(orderMapper.selectById(1L)).thenReturn(order("100.00"));
        when(paymentMapper.selectList(any())).thenReturn(List.of(payment("100.00")));

        assertEquals(0, new BigDecimal("0.00").compareTo(service.compensableRemaining(1L)));
    }

    @Test
    @DisplayName("部分退款 + 赔付流水一并计入已退")
    void partialRefundAndCompensationStack() {
        when(orderMapper.selectById(1L)).thenReturn(order("100.00"));
        when(paymentMapper.selectList(any())).thenReturn(List.of(payment("30.00"), payment("12.00")));

        assertEquals(0, new BigDecimal("58.00").compareTo(service.compensableRemaining(1L)));
    }

    @Test
    @DisplayName("没有退款流水时等于实付")
    void noRefundMeansFullRemaining() {
        when(orderMapper.selectById(1L)).thenReturn(order("100.00"));
        when(paymentMapper.selectList(any())).thenReturn(List.of());

        assertEquals(0, new BigDecimal("100.00").compareTo(service.compensableRemaining(1L)));
    }

    @Test
    @DisplayName("重复支付的 DUP 退款不得挤占可开票/可退额度")
    void duplicatePaymentRefundDoesNotConsumeCeiling() {
        when(orderMapper.selectById(1L)).thenReturn(order("100.00"));
        Payment dup = payment("100.00");
        dup.setRefundNo("DUP2026110100001");
        when(paymentMapper.selectList(any())).thenReturn(List.of(dup));

        // 订单仍是 PAID、本单一分没退：重复支付那笔的冲销不属于本单退款
        assertEquals(0, new BigDecimal("100.00").compareTo(service.compensableRemaining(1L)));
    }

    @Test
    @DisplayName("订单不存在时返回 0，不放行赔付")
    void missingOrderReturnsZero() {
        when(orderMapper.selectById(1L)).thenReturn(null);

        assertEquals(0, BigDecimal.ZERO.compareTo(service.compensableRemaining(1L)));
    }
}
