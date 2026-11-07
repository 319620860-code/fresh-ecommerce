package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.DeliveryMode;
import com.fresh.common.DeliveryReasonCode;
import com.fresh.entity.Address;
import com.fresh.entity.Order;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.DeliveryEligibilityService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 订单 138 缺口：运力风险标记只写三列，绝不改写配送模式与承诺时间。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryCapacityRiskServiceImplTest {

    @Mock private OrderMapper orderMapper;
    @Mock private AddressMapper addressMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private DeliveryEligibilityService deliveryEligibilityService;

    @InjectMocks
    private DeliveryCapacityRiskServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Order.class);
    }

    /** 订单 138 复现：merchant3 + HALF_HOUR + SHIPPED，承诺 22:15，骑手离线 */
    @Test
    @DisplayName("骑手离线：打上 NO_RIDER 标记，配送模式与承诺时间不变")
    void marksRiskWhenNoDispatchableRider() {
        Order order = order138(0, null);
        when(orderMapper.selectList(any())).thenReturn(List.of(order));
        when(addressMapper.selectById(100L)).thenReturn(address());
        when(deliveryEligibilityService.hasDispatchableRider(eq(3L), any())).thenReturn(false);

        int risky = service.refreshMerchant(3L);

        assertEquals(1, risky);
        LambdaUpdateWrapper<Order> update = captureUpdate();
        String set = update.getSqlSet();
        assertTrue(set.contains("capacity_risk="), "必须写入风险标记");
        assertTrue(set.contains("capacity_risk_reason="), "必须写入原因码");
        assertTrue(set.contains("capacity_risk_at="), "必须留痕时间");
        assertTrue(update.getParamNameValuePairs().containsValue(1), "标记值为 1");
        assertTrue(update.getParamNameValuePairs().containsValue(DeliveryReasonCode.NO_RIDER.code()));
        assertProtectionColumnsUntouched(set);
        assertEquals(DeliveryMode.HALF_HOUR.code(), order.getDeliveryMode());
        assertEquals(LocalDateTime.of(2026, 10, 20, 22, 15), order.getExpectedArrivalTime());
    }

    /** 负对照：骑手在线时不产生标记，也不写库 */
    @Test
    @DisplayName("骑手在线：不产生标记，不发起更新")
    void noRiskWhenRiderOnline() {
        when(orderMapper.selectList(any())).thenReturn(List.of(order138(0, null)));
        when(addressMapper.selectById(100L)).thenReturn(address());
        when(deliveryEligibilityService.hasDispatchableRider(eq(3L), any())).thenReturn(true);

        int risky = service.refreshMerchant(3L);

        assertEquals(0, risky);
        verify(orderMapper, never()).update(any(), any());
    }

    /** 运力恢复：清标记与原因，保留 capacity_risk_at 历史痕迹 */
    @Test
    @DisplayName("运力恢复：清标记与原因，保留风险时间作为痕迹")
    void clearsRiskWhenCapacityRestored() {
        when(orderMapper.selectList(any())).thenReturn(List.of(
                order138(1, DeliveryReasonCode.NO_RIDER.code())));
        when(addressMapper.selectById(100L)).thenReturn(address());
        when(deliveryEligibilityService.hasDispatchableRider(eq(3L), any())).thenReturn(true);

        int risky = service.refreshMerchant(3L);

        assertEquals(0, risky);
        LambdaUpdateWrapper<Order> update = captureUpdate();
        String set = update.getSqlSet();
        assertTrue(set.contains("capacity_risk="));
        assertTrue(set.contains("capacity_risk_reason="));
        assertFalse(set.contains("capacity_risk_at"), "恢复不清空历史风险时间");
        assertTrue(update.getParamNameValuePairs().containsValue(0));
        assertProtectionColumnsUntouched(set);
    }

    private Order order138(int risk, String reason) {
        Order order = new Order();
        order.setId(138L);
        order.setOrderNo("ORDER138");
        order.setMerchantId(3L);
        order.setAddressId(100L);
        order.setRiderId(6L);
        order.setRiderName("rider6");
        order.setStatus("SHIPPED");
        order.setDeliveryMode(DeliveryMode.HALF_HOUR.code());
        order.setExpectedArrivalTime(LocalDateTime.of(2026, 10, 20, 22, 15));
        order.setCapacityRisk(risk);
        order.setCapacityRiskReason(reason);
        return order;
    }

    private Address address() {
        Address address = new Address();
        address.setId(100L);
        address.setCity("成都市");
        address.setDistrict("武侯区");
        address.setLatitude(new BigDecimal("30.52"));
        address.setLongitude(new BigDecimal("104.01"));
        return address;
    }

    @SuppressWarnings("unchecked")
    private LambdaUpdateWrapper<Order> captureUpdate() {
        ArgumentCaptor<Wrapper<Order>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(orderMapper).update(isNull(), captor.capture());
        return (LambdaUpdateWrapper<Order>) captor.getValue();
    }

    /** 风险标记不得触碰配送模式、承诺时间、订单状态与骑手绑定 */
    private static void assertProtectionColumnsUntouched(String set) {
        assertFalse(set.contains("delivery_mode"), "不得改写配送模式");
        assertFalse(set.contains("expected_arrival_time"), "不得改写承诺时间");
        assertFalse(set.contains("status"), "不得改写订单状态");
        assertFalse(set.contains("rider_id"), "不得改写骑手绑定");
    }
}
