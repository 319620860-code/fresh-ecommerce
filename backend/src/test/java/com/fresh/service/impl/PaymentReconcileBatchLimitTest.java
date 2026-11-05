package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.fresh.entity.Payment;
import com.fresh.mapper.PaymentMapper;
import com.fresh.service.AlipayGatewayService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * M4：对账查询加批量上限，且方法本身不在长事务内。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PaymentReconcileBatchLimitTest {

    @Mock
    private PaymentMapper paymentMapper;
    @Mock
    private AlipayGatewayService alipayGatewayService;

    @InjectMocks
    private PaymentServiceImpl service;

    @BeforeEach
    void setUp() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), Payment.class);
        ReflectionTestUtils.setField(service, "reconcileBatchLimit", 50);
        when(alipayGatewayService.enabled()).thenReturn(true);
        when(paymentMapper.selectList(any())).thenReturn(List.of());
    }

    @Test
    @DisplayName("近 24h 待/失败支付单查询带 limit 50 与稳定排序")
    @SuppressWarnings("unchecked")
    void batchLimitApplied() {
        service.reconcilePendingAlipay();

        ArgumentCaptor<Wrapper<Payment>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(paymentMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertTrue(sql.contains("limit 50"), sql);
        assertTrue(sql.contains("created_at"), sql);
    }

    @Test
    @DisplayName("对账方法不加事务，避免长事务")
    void notTransactional() throws NoSuchMethodException {
        assertFalse(PaymentServiceImpl.class.getMethod("reconcilePendingAlipay")
                .isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class));
    }
}
