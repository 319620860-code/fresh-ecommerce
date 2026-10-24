package com.fresh.service.impl;

import com.fresh.alert.AlertDispatcher;
import com.fresh.entity.Order;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.SlaAlertMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.NotificationService;
import com.fresh.service.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * D4 履约承诺分层单测：SLA 超时主动赔 ——
 * 首次告警生成即自动退配送费（无需用户申请）/ 免运费订单不赔 /
 * 已有告警不重复赔 / 开关关闭不赔。
 */
@ExtendWith(MockitoExtension.class)
class SlaAutoCompensateTest {

    @Mock private SlaAlertMapper slaAlertMapper;
    @Mock private OrderMapper orderMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private UserMapper userMapper;
    @Mock private OrderService orderService;
    @Mock private NotificationService notificationService;

    private SlaAlertServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new SlaAlertServiceImpl();
        ReflectionTestUtils.setField(service, "slaAlertMapper", slaAlertMapper);
        ReflectionTestUtils.setField(service, "orderMapper", orderMapper);
        ReflectionTestUtils.setField(service, "merchantMapper", merchantMapper);
        ReflectionTestUtils.setField(service, "userMapper", userMapper);
        ReflectionTestUtils.setField(service, "alertDispatcher", new AlertDispatcher() {
            @Override
            public void dispatch(com.fresh.alert.AlertMessage msg) {
                // 测试中不实际派发
            }
        });
        ReflectionTestUtils.setField(service, "orderService", orderService);
        ReflectionTestUtils.setField(service, "notificationService", notificationService);
        ReflectionTestUtils.setField(service, "autoCompensate", true);
    }

    private Order overdueOrder(BigDecimal freight) {
        Order o = new Order();
        o.setId(200L);
        o.setOrderNo("F20261024001");
        o.setUserId(1L);
        o.setMerchantId(7L);
        o.setStatus("SHIPPED");
        o.setExpectedArrivalTime(LocalDateTime.now().minusMinutes(30));
        o.setFreightAmount(freight);
        return o;
    }

    /** 超时 + 有运费：首次告警生成 → 自动退配送费 + 用户收到通知。 */
    @Test
    @DisplayName("超时订单首次告警时自动退配送费并通知用户")
    void overdueOrderAutoCompensatesFreight() {
        when(orderMapper.selectList(any())).thenReturn(List.of(overdueOrder(new BigDecimal("5.00"))));
        when(slaAlertMapper.selectCount(any())).thenReturn(0L);
        when(slaAlertMapper.insert(any(com.fresh.entity.SlaAlert.class))).thenReturn(1);
        when(orderService.compensate(eq(1L), eq("F20261024001"), anyString(),
                any(BigDecimal.class))).thenReturn("RCOMP999");

        service.scan();

        verify(orderService).compensate(eq(1L), eq("F20261024001"), contains("超时"), eq(new BigDecimal("5.00")));
        verify(notificationService).create(eq(1L), eq("SLA"),
                eq("履约超时，配送费已自动退回"), anyString(), anyString(), anyString());
    }

    /** 免运费订单（运费 0）：只告警不赔。 */
    @Test
    @DisplayName("免运费订单超时仅告警，不触发赔付")
    void zeroFreightSkipsCompensation() {
        when(orderMapper.selectList(any())).thenReturn(List.of(overdueOrder(BigDecimal.ZERO)));
        when(slaAlertMapper.selectCount(any())).thenReturn(0L);
        when(slaAlertMapper.insert(any(com.fresh.entity.SlaAlert.class))).thenReturn(1);

        service.scan();

        verify(orderService, never()).compensate(any(), anyString(), anyString(), any());
    }

    /** 已有告警的订单：跳过，绝不重复赔付。 */
    @Test
    @DisplayName("已有告警的订单不重复赔付（幂等）")
    void existingAlertDoesNotCompensateTwice() {
        when(orderMapper.selectList(any())).thenReturn(List.of(overdueOrder(new BigDecimal("5.00"))));
        when(slaAlertMapper.selectCount(any())).thenReturn(1L);

        service.scan();

        verify(orderService, never()).compensate(any(), anyString(), anyString(), any());
    }

    /** 开关关闭：只告警不赔。 */
    @Test
    @DisplayName("主动赔开关关闭时不触发赔付")
    void disabledSwitchSkipsCompensation() {
        ReflectionTestUtils.setField(service, "autoCompensate", false);
        when(orderMapper.selectList(any())).thenReturn(List.of(overdueOrder(new BigDecimal("5.00"))));
        when(slaAlertMapper.selectCount(any())).thenReturn(0L);
        when(slaAlertMapper.insert(any(com.fresh.entity.SlaAlert.class))).thenReturn(1);

        service.scan();

        verify(orderService, never()).compensate(any(), anyString(), anyString(), any());
    }
}
