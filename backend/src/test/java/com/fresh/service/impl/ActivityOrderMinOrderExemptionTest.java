package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.BizException;
import com.fresh.entity.Address;
import com.fresh.entity.DeliveryZone;
import com.fresh.mapper.DeliveryZoneMapper;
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
import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * 活动单起送价豁免（P2-6）：秒杀/预售的活动价本身就低于区域起送价，
 * 不豁免会让这些场次在真后端永远下不了单（镜像 activity.js 早已按豁免放行，这一项镜像更真）。
 * 豁免只作用于起送价，配送范围校验必须照旧拦住。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ActivityOrderMinOrderExemptionTest {

    @Mock private DeliveryZoneMapper deliveryZoneMapper;

    private OrderServiceImpl service;

    @BeforeEach
    void setUp() throws Exception {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), DeliveryZone.class);
        service = new OrderServiceImpl();
        inject("deliveryZoneMapper", deliveryZoneMapper);
        ReflectionTestUtils.setField(service, "freeFreightThreshold", BigDecimal.ZERO);
        DeliveryZone z = new DeliveryZone();
        z.setCity("成都市");
        z.setDeliveryFee(new BigDecimal("6.00"));
        z.setMinOrderAmount(new BigDecimal("29"));
        when(deliveryZoneMapper.selectList(null)).thenReturn(List.of(z));
    }

    private void inject(String name, Object value) throws Exception {
        Field f = OrderServiceImpl.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(service, value);
    }

    private Address chengdu() {
        Address a = new Address();
        a.setId(1L);
        a.setUserId(9L);
        a.setCity("成都市");
        a.setDistrict("高新区");
        a.setDetail("天府大道 1 号");
        return a;
    }

    private BigDecimal freight(boolean allowBelowMin, String total) {
        return ReflectionTestUtils.invokeMethod(service, "calcFreight",
                chengdu(), new BigDecimal(total), allowBelowMin);
    }

    @Test
    @DisplayName("活动单：6.90 元低于起送价 29 也放行，只收配送费")
    void activityOrderIsExemptFromMinOrder() {
        assertEquals(0, new BigDecimal("6.00").compareTo(freight(true, "6.90")));
    }

    @Test
    @DisplayName("普通单：同一金额仍被起送价拦住")
    void normalOrderStillBlocked() {
        BizException ex = assertThrows(BizException.class, () -> freight(false, "6.90"));
        assertTrue(ex.getMessage().contains("未达到该区域起送价"), ex.getMessage());
    }

    @Test
    @DisplayName("豁免不放开配送范围：城市不在任何区域照样拒绝")
    void exemptionDoesNotOpenZoneGate() {
        Address outside = chengdu();
        outside.setCity("拉萨市");
        BizException ex = assertThrows(BizException.class, () -> ReflectionTestUtils.invokeMethod(
                service, "calcFreight", outside, new BigDecimal("6.90"), true));
        assertTrue(ex.getMessage().contains("不在配送范围"), ex.getMessage());
    }
}
