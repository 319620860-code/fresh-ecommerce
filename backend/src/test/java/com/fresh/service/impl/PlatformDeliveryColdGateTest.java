package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.BizException;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.PlatformShipment;
import com.fresh.mapper.LogisticsTraceMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PlatformShipmentMapper;
import com.fresh.service.ColdChainService;
import com.fresh.service.NotificationService;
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

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 平台运力取货前的冷链超温兜底：商家发货已有 assertShippable，平台骑手自动取货
 * 曾是唯一绕过该门的路径（超温商品会被平台直接送出去）。本测试固化「超温不推进状态」。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PlatformDeliveryColdGateTest {

    @Mock private PlatformShipmentMapper shipmentMapper;
    @Mock private OrderMapper orderMapper;
    @Mock private LogisticsTraceMapper traceMapper;
    @Mock private NotificationService notificationService;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private ColdChainService coldChainService;

    private PlatformDeliveryServiceImpl service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), PlatformShipment.class);
        service = new PlatformDeliveryServiceImpl();
        ReflectionTestUtils.setField(service, "shipmentMapper", shipmentMapper);
        ReflectionTestUtils.setField(service, "orderMapper", orderMapper);
        ReflectionTestUtils.setField(service, "traceMapper", traceMapper);
        ReflectionTestUtils.setField(service, "notificationService", notificationService);
        ReflectionTestUtils.setField(service, "orderItemMapper", orderItemMapper);
        ReflectionTestUtils.setField(service, "coldChainService", coldChainService);
        ReflectionTestUtils.setField(service, "pickupDelaySeconds", 60);
    }

    private PlatformShipment dueShipment() {
        PlatformShipment s = new PlatformShipment();
        s.setId(1L);
        s.setOrderId(300L);
        s.setOrderNo("F20261106000001");
        s.setStatus("DISPATCHED");
        s.setDispatchedAt(LocalDateTime.now().minusSeconds(90));
        return s;
    }

    private Order paidColdOrder() {
        Order o = new Order();
        o.setId(300L);
        o.setOrderNo("F20261106000001");
        o.setUserId(1L);
        o.setMerchantId(7L);
        o.setStatus("PAID");
        o.setDeliveryChannel("PLATFORM");
        o.setDeliveryType("COLD_CHAIN");
        return o;
    }

    private void stubSingleDueShipment() {
        when(shipmentMapper.selectList(any())).thenReturn(List.of(dueShipment()), List.of());
        when(orderMapper.selectById(anyLong())).thenReturn(paidColdOrder());
        OrderItem item = new OrderItem();
        item.setOrderId(300L);
        item.setProductId(9L);
        when(orderItemMapper.selectList(any())).thenReturn(List.of(item));
    }

    @Test
    @DisplayName("冷链超温时平台取货不推进状态，运单保持待取货以便复检后重试")
    void coldBreachBlocksPlatformPickup() {
        stubSingleDueShipment();
        doThrow(new BizException("冷链超温拦截：实测 9.0℃")).when(coldChainService)
                .assertShippable(anyLong(), anyList());

        assertEquals(0, service.advance());
        verify(orderMapper, never()).update(any(), any());
        verify(shipmentMapper, never()).update(any(), any());
        verify(notificationService, never()).create(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("温控合规时平台取货照常推进 PAID→SHIPPED")
    void normalColdChainStillAdvances() {
        stubSingleDueShipment();
        when(orderMapper.update(any(), any())).thenReturn(1);

        assertEquals(1, service.advance());
        verify(coldChainService).assertShippable(eq(300L), eq(List.of(9L)));
        verify(shipmentMapper).update(any(), any());
    }
}
