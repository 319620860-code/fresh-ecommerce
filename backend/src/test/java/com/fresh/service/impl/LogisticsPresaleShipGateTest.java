package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.BizException;
import com.fresh.entity.Order;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * R-02 预售到点才发的发货门控：产地预售是「到期统一发货」，未到 expectedDeliveryTime 不得出货。
 * 镜像此前把 expectedDeliveryTime 记在订单上却从不校验（2026-11-02 补齐），这条门在参考实现上先固化。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LogisticsPresaleShipGateTest {

    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper orderItemMapper;

    private LogisticsServiceImpl service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        service = new LogisticsServiceImpl();
        ReflectionTestUtils.setField(service, "orderMapper", orderMapper);
        ReflectionTestUtils.setField(service, "orderItemMapper", orderItemMapper);
        when(orderItemMapper.selectList(any())).thenReturn(List.of());
    }

    private Order presaleOrder(LocalDateTime deliveryTime) {
        Order o = new Order();
        o.setId(300L);
        o.setOrderNo("F20261102000003");
        o.setUserId(1L);
        o.setMerchantId(7L);
        o.setStatus("PAID");
        o.setOrderType("PRESALE");
        o.setDeliveryType("NORMAL");
        o.setPayAmount(new BigDecimal("79.90"));
        o.setExpectedDeliveryTime(deliveryTime);
        return o;
    }

    @Test
    @DisplayName("未到活动发货时间的预售单被拒，且回显统一发货时刻")
    void rejectsBeforeDeliveryTime() {
        when(orderMapper.selectOne(any())).thenReturn(presaleOrder(LocalDateTime.now().plusDays(1)));

        BizException ex = assertThrows(BizException.class,
                () -> service.ship("F20261102000003", 99L, "ADMIN"));
        assertTrue(ex.getMessage().contains("尚未到发货时间"), ex.getMessage());
        assertTrue(ex.getMessage().contains("统一发货"), ex.getMessage());
    }

    @Test
    @DisplayName("过了发货时间的预售单不再被这条门拦（走到后面的状态 CAS）")
    void allowsAfterDeliveryTime() {
        when(orderMapper.selectOne(any())).thenReturn(presaleOrder(LocalDateTime.now().minusHours(1)));
        when(orderMapper.update(any(), any())).thenReturn(0); // 故意让 CAS 失败，只验证已越过预售门

        BizException ex = assertThrows(BizException.class,
                () -> service.ship("F20261102000003", 99L, "ADMIN"));
        assertTrue(ex.getMessage().contains("状态已变更"), ex.getMessage());
    }

    @Test
    @DisplayName("普通单即使带着发货时间也不受预售门控影响（门只认 orderType=PRESALE）")
    void normalOrderNotGated() {
        Order normal = presaleOrder(LocalDateTime.now().plusDays(2));
        normal.setOrderType("NORMAL");
        when(orderMapper.selectOne(any())).thenReturn(normal);
        when(orderMapper.update(any(), any())).thenReturn(0);

        BizException ex = assertThrows(BizException.class,
                () -> service.ship("F20261102000003", 99L, "ADMIN"));
        assertTrue(ex.getMessage().contains("状态已变更"), ex.getMessage());
    }
}
