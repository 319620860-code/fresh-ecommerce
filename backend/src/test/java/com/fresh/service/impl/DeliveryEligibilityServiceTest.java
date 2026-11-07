package com.fresh.service.impl;

import com.fresh.algorithm.RiderCapacity;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.DeliveryMode;
import com.fresh.common.DeliveryReasonCode;
import com.fresh.dto.DeliveryEligibilityVO;
import com.fresh.entity.Address;
import com.fresh.entity.DeliveryZone;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.Rider;
import com.fresh.mapper.DeliveryZoneMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.RiderMapper;
import com.fresh.service.ColdChainZoneService;
import com.fresh.service.GeoService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.when;

/**
 * P0-2 半小时达口径统一：判定顺序、六个不可达原因码、超半径降级而非拒单。
 *
 * <p>固定向量来自验收：门店 30.50,104.00、半径 3km；地址 30.52,104.01（2.5km 命中）；
 * 4.0km 越界必须产出 STANDARD + OUT_OF_RADIUS 且 orderable=true；
 * 地址无坐标必须 NO_COORD 而不是 HALF_HOUR。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryEligibilityServiceTest {

    @Mock private MerchantMapper merchantMapper;
    @Mock private DeliveryZoneMapper deliveryZoneMapper;
    @Mock private ColdChainZoneService coldChainZoneService;
    @Mock private GeoService geoService;
    @Mock private RiderMapper riderMapper;
    @Mock private OrderMapper orderMapper;

    @InjectMocks
    private DeliveryEligibilityServiceImpl service;

    private Merchant merchant;
    private Address address;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Order.class);
    }

    @BeforeEach
    void setUp() {
        merchant = new Merchant();
        merchant.setId(1L);
        merchant.setHalfHourEnabled(1);
        merchant.setBusinessStart(LocalTime.of(0, 0));
        merchant.setBusinessEnd(LocalTime.of(23, 59));
        merchant.setLatitude(new BigDecimal("30.50"));
        merchant.setLongitude(new BigDecimal("104.00"));
        merchant.setDeliveryRadiusKm(new BigDecimal("3.00"));
        merchant.setDeliveryChannel("SELF");

        address = new Address();
        address.setCity("成都市");
        address.setDistrict("武侯区");
        address.setLatitude(new BigDecimal("30.52"));
        address.setLongitude(new BigDecimal("104.01"));

        DeliveryZone zone = new DeliveryZone();
        zone.setCity("成都");
        zone.setHalfHourSupported(1);
        zone.setColdChainSupported(1);
        zone.setDistrict("武侯区");

        when(merchantMapper.selectById(1L)).thenReturn(merchant);
        when(deliveryZoneMapper.selectList(any())).thenReturn(List.of(zone));
        when(geoService.haversine(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenReturn(2.5);
        when(geoService.withinRadius(anyDouble(), anyDouble())).thenReturn(true);
        when(geoService.etaMinutes(anyDouble(), anyBoolean())).thenReturn(20);
        when(riderMapper.selectList(any())).thenReturn(List.of(rider(1L, RiderCapacity.IDLE)));
        when(orderMapper.selectList(any())).thenReturn(Collections.emptyList());
    }

    @Test
    @DisplayName("2.5km 在 3km 半径内：半小时达")
    void withinRadiusIsHalfHour() {
        DeliveryEligibilityVO vo = service.evaluate(1L, address, false);

        assertEquals(DeliveryMode.HALF_HOUR.code(), vo.getMode());
        assertTrue(vo.isOrderable());
        assertNull(vo.getReasonCode());
        assertEquals(new BigDecimal("2.50"), vo.getDistanceKm());
    }

    @Test
    @DisplayName("4.0km 超 3km 半径：降级 STANDARD + OUT_OF_RADIUS，不拒单")
    void outOfRadiusDowngradesInsteadOfRejects() {
        when(geoService.haversine(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenReturn(4.0);
        when(geoService.withinRadius(4.0, 3.0)).thenReturn(false);

        DeliveryEligibilityVO vo = service.evaluate(1L, address, false);

        assertEquals(DeliveryMode.STANDARD.code(), vo.getMode());
        assertEquals(DeliveryReasonCode.OUT_OF_RADIUS.code(), vo.getReasonCode());
        assertTrue(vo.isOrderable(), "超半径只降级，订单必须可创建");
        assertEquals(new BigDecimal("4.00"), vo.getDistanceKm());
    }

    @Test
    @DisplayName("地址无坐标：NO_COORD，不得标半小时达")
    void missingAddressCoordIsNoCoord() {
        address.setLatitude(null);

        DeliveryEligibilityVO vo = service.evaluate(1L, address, false);

        assertEquals(DeliveryMode.STANDARD.code(), vo.getMode());
        assertEquals(DeliveryReasonCode.NO_COORD.code(), vo.getReasonCode());
        assertTrue(vo.isOrderable());
        assertNull(vo.getDistanceKm());
    }

    @Test
    @DisplayName("门店无坐标：NO_COORD")
    void missingMerchantCoordIsNoCoord() {
        merchant.setLatitude(null);

        DeliveryEligibilityVO vo = service.evaluate(1L, address, false);

        assertEquals(DeliveryReasonCode.NO_COORD.code(), vo.getReasonCode());
        assertTrue(vo.isOrderable());
    }

    @Test
    @DisplayName("城市不在任何配送区域：CITY_UNSUPPORTED 且拒单")
    void cityUnsupportedRejectsOrder() {
        when(deliveryZoneMapper.selectList(any())).thenReturn(Collections.emptyList());

        DeliveryEligibilityVO vo = service.evaluate(1L, address, false);

        assertEquals(DeliveryReasonCode.CITY_UNSUPPORTED.code(), vo.getReasonCode());
        assertFalse(vo.isOrderable(), "城市完全不支持配送才拒单");
        assertTrue(DeliveryReasonCode.CITY_UNSUPPORTED.rejectsOrder());
    }

    @Test
    @DisplayName("冷链单区县未覆盖：DISTRICT_UNSUPPORTED，降级不拒单")
    void coldChainDistrictUncoveredDowngrades() {
        when(coldChainZoneService.evaluate("成都市", "武侯区")).thenReturn(
                new ColdChainZoneService.Coverage(false, "", "该区县暂无冷链配送覆盖",
                        "成都市", "武侯区", false));

        DeliveryEligibilityVO vo = service.evaluate(1L, address, true);

        assertEquals(DeliveryMode.STANDARD.code(), vo.getMode());
        assertEquals(DeliveryReasonCode.DISTRICT_UNSUPPORTED.code(), vo.getReasonCode());
        assertTrue(vo.isOrderable());
    }

    @Test
    @DisplayName("非冷链单不参与区县冷链覆盖判定")
    void normalOrderIgnoresColdChainCoverage() {
        when(coldChainZoneService.evaluate(any(), any())).thenReturn(
                new ColdChainZoneService.Coverage(false, "", "该区县暂无冷链配送覆盖",
                        "成都市", "武侯区", false));

        DeliveryEligibilityVO vo = service.evaluate(1L, address, false);

        assertEquals(DeliveryMode.HALF_HOUR.code(), vo.getMode());
    }

    @Test
    @DisplayName("非营业时段：OFF_HOURS")
    void offHoursDowngrades() {
        merchant.setBusinessStart(LocalTime.now().minusHours(3));
        merchant.setBusinessEnd(LocalTime.now().minusHours(2));

        DeliveryEligibilityVO vo = service.evaluate(1L, address, false);

        assertEquals(DeliveryMode.STANDARD.code(), vo.getMode());
        assertEquals(DeliveryReasonCode.OFF_HOURS.code(), vo.getReasonCode());
        assertTrue(vo.isOrderable());
    }

    @Test
    @DisplayName("自有渠道无骑手：NO_RIDER")
    void noRiderDowngrades() {
        when(riderMapper.selectList(any())).thenReturn(Collections.emptyList());

        DeliveryEligibilityVO vo = service.evaluate(1L, address, false);

        assertEquals(DeliveryMode.STANDARD.code(), vo.getMode());
        assertEquals(DeliveryReasonCode.NO_RIDER.code(), vo.getReasonCode());
        assertTrue(vo.isOrderable());
    }

    @Test
    @DisplayName("平台运力渠道不参与自有骑手池预判")
    void platformChannelSkipsRiderJudge() {
        merchant.setDeliveryChannel("PLATFORM");
        when(riderMapper.selectList(any())).thenReturn(Collections.emptyList());

        DeliveryEligibilityVO vo = service.evaluate(1L, address, false);

        assertEquals(DeliveryMode.HALF_HOUR.code(), vo.getMode());
        assertNull(vo.getReasonCode());
    }

    @Test
    @DisplayName("支付后复判可跳过运力：骑手短暂离线不撤销承诺")
    void recheckCanSkipRiderCapacity() {
        when(riderMapper.selectList(any())).thenReturn(Collections.emptyList());

        DeliveryEligibilityVO vo = service.evaluate(1L, address, false, false);

        assertEquals(DeliveryMode.HALF_HOUR.code(), vo.getMode());
    }

    @Test
    @DisplayName("商家未开通半小时达：STANDARD 且不产生降级原因码")
    void halfHourDisabledIsPlainStandard() {
        merchant.setHalfHourEnabled(0);

        DeliveryEligibilityVO vo = service.evaluate(1L, address, false);

        assertEquals(DeliveryMode.STANDARD.code(), vo.getMode());
        assertNull(vo.getReasonCode());
        assertTrue(vo.isOrderable());
    }

    @Test
    @DisplayName("六个原因码里只有 CITY_UNSUPPORTED 拒单")
    void onlyCityUnsupportedRejectsOrder() {
        assertEquals(6, DeliveryReasonCode.values().length, "原因码必须固定为 6 个");
        for (DeliveryReasonCode code : DeliveryReasonCode.values()) {
            assertEquals(code == DeliveryReasonCode.CITY_UNSUPPORTED, code.rejectsOrder(),
                    code.code() + " 的拒单语义不正确");
        }
    }

    @Test
    @DisplayName("运力风险标记：全部骑手离线返回 false（不经营业时段）")
    void hasDispatchableRiderFalseWhenAllOffline() {
        when(riderMapper.selectList(any())).thenReturn(List.of(rider(1L, RiderCapacity.OFFLINE)));

        assertFalse(service.hasDispatchableRider(1L, address));
    }

    @Test
    @DisplayName("运力风险标记：在线且有并单余量返回 true（负对照）")
    void hasDispatchableRiderTrueWhenOnline() {
        assertTrue(service.hasDispatchableRider(1L, address));
    }

    @Test
    @DisplayName("运力风险标记：平台运力渠道不适用，返回 true")
    void hasDispatchableRiderIgnoresPlatformChannel() {
        merchant.setDeliveryChannel("PLATFORM");

        assertTrue(service.hasDispatchableRider(1L, address));
    }

    @Test
    @DisplayName("运力风险标记：地址缺坐标无法判定，不打标")
    void hasDispatchableRiderTrueWhenCoordMissing() {
        address.setLatitude(null);

        assertTrue(service.hasDispatchableRider(1L, address));
    }

    @Test
    @DisplayName("运力风险标记：地址缺失且全部离线，退化为在线余量判定")
    void hasDispatchableRiderFalseWhenAddressMissingAndAllOffline() {
        when(riderMapper.selectList(any())).thenReturn(List.of(rider(1L, RiderCapacity.OFFLINE)));

        assertFalse(service.hasDispatchableRider(1L, null));
    }

    private Rider rider(Long id, String status) {
        Rider rider = new Rider();
        rider.setId(id);
        rider.setStatus(status);
        rider.setMaxLoad(3);
        rider.setServiceRadiusKm(new BigDecimal("3.00"));
        rider.setLatitude(new BigDecimal("30.60"));
        rider.setLongitude(new BigDecimal("104.00"));
        return rider;
    }
}
