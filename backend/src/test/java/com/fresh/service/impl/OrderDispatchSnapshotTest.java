package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.algorithm.RiderCapacity;
import com.fresh.entity.Address;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.Rider;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.GeoService;
import com.fresh.service.RiderCapacityService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 派单时效快照的补算口径（论文 4.6 自动派单闭环的前提）。
 *
 * <p>缺陷现场：种子直插的 PAID 单没有 eta_minutes / delivery_distance_km 快照，
 * autoRetryDispatch 在算 ETA 前就 continue，商家端永远显示「未挂骑手」，
 * 手动「重新派单」也只会抛「订单缺少配送距离快照」——自动补派形同不存在。
 * 快照缺失时应当用商家坐标↔收货坐标现算，而不是静默跳过。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderDispatchSnapshotTest {

    @Mock private OrderMapper orderMapper;
    @Mock private AddressMapper addressMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private GeoService geoService;
    @Mock private RiderCapacityService riderCapacityService;

    private OrderServiceImpl service;
    private DeliveryService delivery;

    @BeforeEach
    void setUp() throws Exception {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Order.class);
        delivery = new DeliveryService();
        injectInto(DeliveryService.class, delivery, "orderMapper", orderMapper);
        injectInto(DeliveryService.class, delivery, "addressMapper", addressMapper);
        injectInto(DeliveryService.class, delivery, "merchantMapper", merchantMapper);
        injectInto(DeliveryService.class, delivery, "geoService", geoService);
        injectInto(DeliveryService.class, delivery, "riderCapacityService", riderCapacityService);
        service = new OrderServiceImpl();
        inject("orderMapper", orderMapper);
        inject("addressMapper", addressMapper);
        inject("merchantMapper", merchantMapper);
        inject("geoService", geoService);
        inject("riderCapacityService", riderCapacityService);
        inject("deliveryService", delivery);
    }

    private void inject(String name, Object value) throws Exception {
        injectInto(OrderServiceImpl.class, service, name, value);
    }

    private void injectInto(Class<?> type, Object target, String name, Object value) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    /** 快照缺失时按商家↔收货坐标补算 ETA；坐标也没有才返回 null（判据可枚举，不静默） */
    private Integer resolveEta(Order order, Address address) throws Exception {
        Method m = DeliveryService.class.getDeclaredMethod("resolveDispatchEta", Order.class, Address.class);
        m.setAccessible(true);
        return (Integer) m.invoke(delivery, order, address);
    }

    private Order seedOrder() {
        Order o = new Order();
        o.setId(2L);
        o.setOrderNo("FDEMO0008GREEN");
        o.setStatus("PAID");
        o.setMerchantId(1L);
        o.setAddressId(1L);
        o.setDeliveryMode("STANDARD");
        o.setEtaMinutes(null);
        o.setDeliveryDistanceKm(null);
        return o;
    }

    private Address seededAddress() {
        Address a = new Address();
        a.setId(1L);
        a.setLatitude(new BigDecimal("30.639400"));
        a.setLongitude(new BigDecimal("104.063300"));
        return a;
    }

    @Test
    @DisplayName("下单快照在位时直接沿用，不重新估算")
    void usesExistingSnapshot() throws Exception {
        Order order = seedOrder();
        order.setEtaMinutes(40);
        assertEquals(40, resolveEta(order, seededAddress()));
        verify(geoService, never()).etaMinutes(anyDouble(), anyBoolean());
    }

    @Test
    @DisplayName("缺距离快照时按商家坐标↔收货坐标现算，而不是跳过派单")
    void computesEtaWhenSnapshotMissing() throws Exception {
        Merchant merchant = new Merchant();
        merchant.setId(1L);
        merchant.setLatitude(new BigDecimal("30.578900"));
        merchant.setLongitude(new BigDecimal("103.947600"));
        when(merchantMapper.selectById(1L)).thenReturn(merchant);
        when(geoService.haversine(30.578900, 103.947600, 30.639400, 104.063300)).thenReturn(12.96);
        when(geoService.etaMinutes(12.96, false)).thenReturn(42);

        assertEquals(42, resolveEta(seedOrder(), seededAddress()));
    }

    @Test
    @DisplayName("商家或收货坐标缺失才判不可派单，返回 null 由调用方给出原因")
    void returnsNullWhenNoCoordinates() throws Exception {
        when(merchantMapper.selectById(1L)).thenReturn(null);
        assertNull(resolveEta(seedOrder(), seededAddress()));
    }

    @Test
    @DisplayName("自动补派遇到无快照的历史单要真的去挂骑手，而不是静默 continue")
    void autoRetryDispatchClaimsSnapshotlessOrder() {
        when(orderMapper.selectList(any())).thenReturn(Collections.singletonList(seedOrder()));
        when(addressMapper.selectById(1L)).thenReturn(seededAddress());
        Merchant merchant = new Merchant();
        merchant.setId(1L);
        merchant.setLatitude(new BigDecimal("30.578900"));
        merchant.setLongitude(new BigDecimal("103.947600"));
        when(merchantMapper.selectById(1L)).thenReturn(merchant);
        when(geoService.haversine(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenReturn(12.96);
        when(geoService.etaMinutes(anyDouble(), anyBoolean())).thenReturn(42);
        Rider rider = new Rider();
        rider.setId(4L);
        rider.setName("骑手阿速");
        when(riderCapacityService.claim(eq(1L), anyDouble(), anyDouble(), eq(42), eq(0)))
                .thenReturn(new RiderCapacityService.ClaimOutcome(rider, RiderCapacity.Reason.ASSIGNED, "已挂单"));

        int claimed = service.autoRetryDispatch();

        assertEquals(1, claimed, "缺快照的单被静默跳过，本轮补派 0 单");
        ArgumentCaptor<Order> cap = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).updateById(cap.capture());
        assertEquals(4L, cap.getValue().getRiderId());
        verify(riderCapacityService).claim(eq(1L), anyDouble(), anyDouble(), eq(42), eq(0));
    }
}
