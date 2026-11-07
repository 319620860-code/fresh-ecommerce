package com.fresh.contract;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.algorithm.RiderCapacity;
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
import com.fresh.service.impl.DeliveryEligibilityServiceImpl;
import com.fresh.service.impl.GeoServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

/**
 * P2-D4 半小时达口径固定向量回归（6 步判定）。
 *
 * <p>向量表：{@code src/test/resources/vectors/delivery-eligibility-vectors.csv}。
 * 每行锁定一次完整判定：坐标完整性 → 门店半径 → 城市配送区域 → 区县冷链覆盖 → 营业时段 → 运力可派。
 * 任何人改坏顺序、边界（距离正好等于半径 / 略超半径）或原因码语义，这里必须立刻失败。</p>
 *
 * <p>距离由向量表钉死，{@link GeoServiceImpl#withinRadius} 仍走生产实现，
 * 因此「等于半径放行、超 0.01km 降级」锁的是真实比较语义，而不是 mock 的返回值。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryEligibilityVectorTest {

    private static final long MERCHANT_ID = 1L;

    @Mock private MerchantMapper merchantMapper;
    @Mock private DeliveryZoneMapper deliveryZoneMapper;
    @Mock private ColdChainZoneService coldChainZoneService;
    @Spy private GeoServiceImpl geoService = new GeoServiceImpl();
    @Mock private RiderMapper riderMapper;
    @Mock private OrderMapper orderMapper;

    @InjectMocks
    private DeliveryEligibilityServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Order.class);
    }

    @DisplayName("半小时达六步判定固定向量")
    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void fixedVector(Vector v) {
        Merchant merchant = merchant(v);
        Address address = address(v);

        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant);
        when(deliveryZoneMapper.selectList(any())).thenReturn(zones(v.zoneCities()));
        when(riderMapper.selectList(any())).thenReturn(riders(v.riderPool()));
        when(orderMapper.selectList(any())).thenReturn(occupyingOrders(v.riderPool()));
        if (v.requireColdChain()) {
            when(coldChainZoneService.evaluate(v.city(), v.district())).thenReturn(
                    new ColdChainZoneService.Coverage(Boolean.TRUE.equals(v.coldChainCovered()),
                            "向量夹具配送区", "向量夹具冷链结论", v.city(), v.district(), false));
        }
        doReturn(v.distanceKm().doubleValue()).when(geoService)
                .haversine(anyDouble(), anyDouble(), anyDouble(), anyDouble());

        DeliveryEligibilityVO vo = service.evaluate(MERCHANT_ID, address, v.requireColdChain());

        assertEquals(v.expectedMode(), vo.getMode(), v.id() + " 配送模式");
        assertEquals(v.expectedReasonCode(), vo.getReasonCode(), v.id() + " 原因码");
        assertEquals(v.expectedOrderable(), vo.isOrderable(), v.id() + " 是否可下单");
        if (v.expectedDistanceKm() == null) {
            assertNull(vo.getDistanceKm(), v.id() + " 距离");
        } else {
            assertNotNull(vo.getDistanceKm(), v.id() + " 距离");
            assertEquals(0, v.expectedDistanceKm().compareTo(vo.getDistanceKm()), v.id() + " 距离");
        }
        if (v.expectedReasonCode() != null) {
            DeliveryReasonCode code = DeliveryReasonCode.fromCode(v.expectedReasonCode());
            assertNotNull(code, v.id() + " 原因码必须是六码之一：" + v.expectedReasonCode());
            assertEquals(code.label(), vo.getReasonText(), v.id() + " 原因文案");
            assertEquals(code == DeliveryReasonCode.CITY_UNSUPPORTED, !vo.isOrderable(),
                    v.id() + " 只有 CITY_UNSUPPORTED 可以拒单");
        }
    }

    private static Merchant merchant(Vector v) {
        Merchant merchant = new Merchant();
        merchant.setId(MERCHANT_ID);
        merchant.setHalfHourEnabled(v.halfHourEnabled());
        merchant.setDeliveryChannel(v.deliveryChannel());
        merchant.setLatitude(v.merchantLat());
        merchant.setLongitude(v.merchantLng());
        merchant.setDeliveryRadiusKm(v.radiusKm());
        if ("OFF_NOW".equals(v.businessWindow())) {
            LocalTime now = LocalTime.now();
            merchant.setBusinessStart(now.plusHours(2));
            merchant.setBusinessEnd(now.plusHours(3));
        } else {
            merchant.setBusinessStart(LocalTime.MIN);
            merchant.setBusinessEnd(LocalTime.MAX);
        }
        return merchant;
    }

    private static Address address(Vector v) {
        Address address = new Address();
        address.setCity(v.city());
        address.setDistrict(v.district());
        address.setLatitude(v.addressLat());
        address.setLongitude(v.addressLng());
        return address;
    }

    private static List<DeliveryZone> zones(String zoneCities) {
        if (zoneCities == null) {
            return Collections.emptyList();
        }
        return Arrays.stream(zoneCities.split("\\|")).map(name -> {
            DeliveryZone zone = new DeliveryZone();
            zone.setCity(name);
            zone.setHalfHourSupported(1);
            zone.setColdChainSupported(1);
            zone.setDeliveryFee(new BigDecimal("6.00"));
            zone.setMinOrderAmount(new BigDecimal("29"));
            return zone;
        }).toList();
    }

    private static List<Rider> riders(String riderPool) {
        if ("EMPTY".equals(riderPool)) {
            return Collections.emptyList();
        }
        boolean full = "FULL".equals(riderPool);
        Rider rider = new Rider();
        rider.setId(1L);
        rider.setStatus(full ? RiderCapacity.DISPATCHED : RiderCapacity.IDLE);
        rider.setMaxLoad(full ? 1 : 3);
        rider.setServiceRadiusKm(new BigDecimal("3.00"));
        rider.setLatitude(new BigDecimal("30.60"));
        rider.setLongitude(new BigDecimal("104.00"));
        return List.of(rider);
    }

    private static List<Order> occupyingOrders(String riderPool) {
        if (!"FULL".equals(riderPool)) {
            return Collections.emptyList();
        }
        Order order = new Order();
        order.setMerchantId(MERCHANT_ID);
        order.setRiderId(1L);
        order.setStatus("CREATED");
        return List.of(order);
    }

    private static Stream<Vector> vectors() throws IOException {
        try (InputStream in = Objects.requireNonNull(
                DeliveryEligibilityVectorTest.class.getResourceAsStream("/vectors/delivery-eligibility-vectors.csv"),
                "缺少向量文件 delivery-eligibility-vectors.csv")) {
            List<Vector> list = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .lines().skip(1).filter(line -> !line.isBlank()).map(Vector::parse).toList();
            return list.stream();
        }
    }

    private record Vector(String id, String caseName, BigDecimal distanceKm, BigDecimal radiusKm,
                          BigDecimal merchantLat, BigDecimal merchantLng,
                          BigDecimal addressLat, BigDecimal addressLng,
                          String city, String district, String zoneCities,
                          boolean requireColdChain, Boolean coldChainCovered, String businessWindow,
                          int halfHourEnabled, String deliveryChannel, String riderPool,
                          String expectedMode, String expectedReasonCode, boolean expectedOrderable,
                          BigDecimal expectedDistanceKm) {

        static Vector parse(String line) {
            String[] f = line.split(",", -1);
            if (f.length != 21) {
                throw new IllegalArgumentException("向量列数应为 21，实际 " + f.length + "：" + line);
            }
            return new Vector(f[0].trim(), f[1].trim(), decimal(f[2]), decimal(f[3]), decimal(f[4]),
                    decimal(f[5]), decimal(f[6]), decimal(f[7]), text(f[8]), text(f[9]), text(f[10]),
                    Boolean.parseBoolean(f[11].trim()), bool(f[12]), f[13].trim(),
                    Integer.parseInt(f[14].trim()), f[15].trim(), f[16].trim(),
                    f[17].trim(), text(f[18]), Boolean.parseBoolean(f[19].trim()), decimal(f[20]));
        }

        private static Boolean bool(String raw) {
            String s = raw == null ? "" : raw.trim();
            return s.isEmpty() || "-".equals(s) ? null : Boolean.parseBoolean(s);
        }

        private static BigDecimal decimal(String raw) {
            String s = raw == null ? "" : raw.trim();
            return s.isEmpty() || "-".equals(s) ? null : new BigDecimal(s);
        }

        private static String text(String raw) {
            String s = raw == null ? "" : raw.trim();
            return s.isEmpty() || "-".equals(s) ? null : s;
        }

        @Override
        public String toString() {
            return id + " " + caseName;
        }
    }
}
