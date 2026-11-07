package com.fresh.contract;

import com.fresh.common.BizException;
import com.fresh.entity.Address;
import com.fresh.entity.DeliveryZone;
import com.fresh.mapper.DeliveryZoneMapper;
import com.fresh.service.impl.OrderServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * P2-D4 运费口径固定向量回归。
 *
 * <p>向量表：{@code src/test/resources/vectors/freight-vectors.csv}。
 * 锁定 {@code OrderServiceImpl.calcFreight} 的四件事：城市必须在配送区域、起送价（含活动豁免）、
 * 满额免运费门槛（含等于门槛）、以及各档位配送费取值。判定顺序也一并锁住：
 * 先起送价、再满额免运、最后回落档位配送费。</p>
 *
 * <p>只读测试：不改任何业务逻辑，通过反射调用现有私有方法，方法一旦改名或改签名这条回归会立刻失败。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FreightVectorTest {

    @Mock private DeliveryZoneMapper deliveryZoneMapper;

    private OrderServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new OrderServiceImpl();
        ReflectionTestUtils.setField(service, "deliveryZoneMapper", deliveryZoneMapper);
    }

    @DisplayName("运费档位与免运门槛固定向量")
    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void fixedVector(Vector v) {
        ReflectionTestUtils.setField(service, "freeFreightThreshold", v.freeFreightThreshold());
        when(deliveryZoneMapper.selectList(any())).thenReturn(zones(v.zoneCity(), v.deliveryFee(), v.minOrderAmount()));

        Address address = new Address();
        address.setCity(v.city());
        address.setDistrict("武侯区");

        switch (v.expectedOutcome()) {
            case "FEE", "FREE" -> {
                BigDecimal actual = freight(address, v.orderTotal(), v.allowBelowMin());
                assertNotNull(actual, v.id() + " 运费不得为 null");
                assertEquals(0, v.expectedFreight().compareTo(actual),
                        v.id() + " 期望运费 " + v.expectedFreight() + "，实际 " + actual);
            }
            case "REJECT" -> {
                BizException ex = assertThrows(BizException.class,
                        () -> freight(address, v.orderTotal(), v.allowBelowMin()), v.id() + " 应被起送价拦截");
                assertTrue(ex.getMessage().contains("未达到该区域起送价"), v.id() + " 异常文案：" + ex.getMessage());
            }
            case "NO_ZONE" -> {
                BizException ex = assertThrows(BizException.class,
                        () -> freight(address, v.orderTotal(), v.allowBelowMin()), v.id() + " 应被配送范围拦截");
                assertTrue(ex.getMessage().contains("不在配送范围"), v.id() + " 异常文案：" + ex.getMessage());
            }
            default -> throw new IllegalArgumentException(v.id() + " 未知期望结果：" + v.expectedOutcome());
        }
    }

    private BigDecimal freight(Address address, BigDecimal total, boolean allowBelowMin) {
        return ReflectionTestUtils.invokeMethod(service, "calcFreight", address, total, allowBelowMin);
    }

    private static List<DeliveryZone> zones(String zoneCity, BigDecimal fee, BigDecimal minOrderAmount) {
        if (zoneCity == null) {
            return Collections.emptyList();
        }
        DeliveryZone zone = new DeliveryZone();
        zone.setZoneName(zoneCity + "配送区");
        zone.setCity(zoneCity);
        zone.setDeliveryFee(fee);
        zone.setMinOrderAmount(minOrderAmount);
        return List.of(zone);
    }

    private static Stream<Vector> vectors() throws IOException {
        try (InputStream in = Objects.requireNonNull(
                FreightVectorTest.class.getResourceAsStream("/vectors/freight-vectors.csv"),
                "缺少向量文件 freight-vectors.csv")) {
            List<Vector> list = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .lines().skip(1).filter(line -> !line.isBlank()).map(Vector::parse).toList();
            return list.stream();
        }
    }

    private record Vector(String id, String caseName, String city, String zoneCity,
                          BigDecimal deliveryFee, BigDecimal minOrderAmount, BigDecimal freeFreightThreshold,
                          BigDecimal orderTotal, boolean allowBelowMin,
                          String expectedOutcome, BigDecimal expectedFreight) {

        static Vector parse(String line) {
            String[] f = line.split(",", -1);
            if (f.length != 11) {
                throw new IllegalArgumentException("向量列数应为 11，实际 " + f.length + "：" + line);
            }
            return new Vector(f[0].trim(), f[1].trim(), text(f[2]), text(f[3]), decimal(f[4]), decimal(f[5]),
                    decimal(f[6]), decimal(f[7]), Boolean.parseBoolean(f[8].trim()), f[9].trim(), decimal(f[10]));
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
