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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * D4 履约承诺分层单测：SLA 超时主动赔 ——
 * 超时即自动退配送费（无需用户申请）/ 免运费订单改发补偿券（满额免运费后无额可退，
 * 承诺不能落空）/ 赔付幂等由「赔付通知 bizNo 判存」把关（与告警是否本次新建解耦）/ 开关关闭不赔。
 */
@ExtendWith(MockitoExtension.class)
class SlaAutoCompensateTest {

    @Mock private SlaAlertMapper slaAlertMapper;
    @Mock private OrderMapper orderMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private UserMapper userMapper;
    @Mock private OrderService orderService;
    @Mock private NotificationService notificationService;
    @Mock private com.fresh.service.CouponService couponService;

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
        ReflectionTestUtils.setField(service, "couponService", couponService);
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

    /**
     * 免运费订单（运费 0）：满 49 免运费后「退配送费」无额可退，承诺改由补偿券兑付。
     * 这一档不是锦上添花——播种锚点单 FDEMO0001SHIP 就是超时 135 分钟的免运费单，
     * 旧口径下它零退款零通知，「超时必赔」演示屏永久空白。
     */
    @Test
    @DisplayName("免运费订单超时改发补偿券并通知用户")
    void zeroFreightGrantsCompensationCoupon() {
        when(orderMapper.selectList(any())).thenReturn(List.of(overdueOrder(BigDecimal.ZERO)));
        when(slaAlertMapper.selectCount(any())).thenReturn(0L);
        when(slaAlertMapper.insert(any(com.fresh.entity.SlaAlert.class))).thenReturn(1);
        when(couponService.grantCompensation(1L, 200L, "FREEFREIGHT")).thenReturn(1);

        service.scan();

        verify(orderService, never()).compensate(any(), anyString(), anyString(), any());
        verify(notificationService).create(eq(1L), eq("SLA"), eq("履约超时，补偿券已发放"),
                contains("免运费"), eq("SLA_FREEFREIGHT_COMP:200"), anyString());
    }

    /** 免运费档幂等：已发过凭据（通知 bizNo 存在）就不再发券。 */
    @Test
    @DisplayName("免运费补偿券按凭据判存，重复扫描不二次发券")
    void zeroFreightCouponIsIdempotentByProof() {
        when(orderMapper.selectList(any())).thenReturn(List.of(overdueOrder(BigDecimal.ZERO)));
        when(slaAlertMapper.selectCount(any())).thenReturn(1L);
        when(notificationService.existsByBizNo("SLA_FREEFREIGHT_COMP:200")).thenReturn(true);

        service.scan();

        verify(couponService, never()).grantCompensation(anyLong(), anyLong(), anyString());
    }

    /** 有运费的单只走退运费档，不再叠一张免运费券（两档按运费有无互斥）。 */
    @Test
    @DisplayName("有配送费的超时单不叠免运费补偿券")
    void freightOrderDoesNotStackFreeFreightCoupon() {
        when(orderMapper.selectList(any())).thenReturn(List.of(overdueOrder(new BigDecimal("5.00"))));
        when(slaAlertMapper.selectCount(any())).thenReturn(0L);
        when(slaAlertMapper.insert(any(com.fresh.entity.SlaAlert.class))).thenReturn(1);
        when(orderService.compensate(eq(1L), eq("F20261024001"), anyString(),
                any(BigDecimal.class))).thenReturn("RCOMP777");

        service.scan();

        verify(couponService, never()).grantCompensation(anyLong(), anyLong(), anyString());
    }

    /** 已有告警 + 已有赔付凭据：幂等闸门拦住，绝不重复退钱。 */
    @Test
    @DisplayName("已赔过的订单不重复赔付（按赔付凭据判存，与告警是否新建无关）")
    void existingCompensationProofDoesNotCompensateTwice() {
        when(orderMapper.selectList(any())).thenReturn(List.of(overdueOrder(new BigDecimal("5.00"))));
        when(slaAlertMapper.selectCount(any())).thenReturn(1L);
        when(notificationService.existsByBizNo("SLA_COMPENSATE:200")).thenReturn(true);

        service.scan();

        verify(orderService, never()).compensate(any(), anyString(), anyString(), any());
    }

    /**
     * 告警早已存在、但从没赔过（播种锚点单、上一轮只告警未赔的单）：本轮补赔。
     * 赔付与告警解耦正是这次改的口径——否则「超时必赔」对这批单永远不兑现。
     */
    @Test
    @DisplayName("告警已存在但未赔过的订单补退配送费")
    void existingAlertWithoutCompensationStillCompensates() {
        when(orderMapper.selectList(any())).thenReturn(List.of(overdueOrder(new BigDecimal("5.00"))));
        when(slaAlertMapper.selectCount(any())).thenReturn(1L);
        when(orderService.compensate(eq(1L), eq("F20261024001"), anyString(),
                any(BigDecimal.class))).thenReturn("RCOMP888");

        service.scan();

        verify(orderService).compensate(eq(1L), eq("F20261024001"), contains("超时"), eq(new BigDecimal("5.00")));
        verify(slaAlertMapper, never()).insert(any(com.fresh.entity.SlaAlert.class));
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
