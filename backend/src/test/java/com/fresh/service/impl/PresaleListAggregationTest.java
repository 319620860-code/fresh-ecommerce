package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.UserContext;
import com.fresh.dto.PresaleActivityVO;
import com.fresh.entity.Order;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.PresaleOrder;
import com.fresh.entity.Product;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.PresaleOrderMapper;
import com.fresh.mapper.ProductMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * M2：预售活动列表 N+1 整改 —— 已预约数量一次 group by 聚合，「我的记录」一次 IN 查询。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PresaleListAggregationTest {

    @Mock
    private PresaleActivityMapper presaleActivityMapper;
    @Mock
    private PresaleOrderMapper presaleOrderMapper;
    @Mock
    private ProductMapper productMapper;
    @Mock
    private OrderMapper orderMapper;

    @InjectMocks
    private PresaleServiceImpl service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), PresaleActivity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), PresaleOrder.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        UserContext.setUserId(99L);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private PresaleActivity activity(long id, long productId) {
        PresaleActivity a = new PresaleActivity();
        a.setId(id);
        a.setProductId(productId);
        a.setTitle("预售-" + id);
        a.setPresalePrice(new BigDecimal("29.9"));
        a.setPresaleStock(8);
        a.setLimitPerUser(2);
        a.setStatus(1);
        a.setStartTime(LocalDateTime.now().minusHours(1));
        a.setEndTime(LocalDateTime.now().plusHours(1));
        a.setDeliveryTime(LocalDateTime.now().plusDays(3));
        return a;
    }

    private Product product(long id) {
        Product p = new Product();
        p.setId(id);
        p.setName("商品-" + id);
        return p;
    }

    @Test
    @DisplayName("两场活动：聚合与一次 IN 查询，预约数量口径与逐场一致")
    void aggregatesWithoutNPlusOne() {
        when(presaleActivityMapper.selectList(any()))
                .thenReturn(List.of(activity(1L, 10L), activity(2L, 20L)));
        when(productMapper.selectBatchIds(any()))
                .thenReturn(List.of(product(10L), product(20L)));
        when(presaleOrderMapper.selectMaps(any())).thenReturn(List.of(
                Map.of("activity_id", 1L, "cnt", 4L),
                Map.of("activity_id", 2L, "cnt", 2L)));
        when(presaleOrderMapper.selectList(any())).thenReturn(List.of(
                record(1L, 111L), record(2L, 222L)));
        when(orderMapper.selectList(any())).thenReturn(List.of(order(111L)));

        List<PresaleActivityVO> vos = service.listActivities();

        PresaleActivityVO first = vos.stream().filter(v -> v.getId() == 1L).findFirst().orElseThrow();
        PresaleActivityVO second = vos.stream().filter(v -> v.getId() == 2L).findFirst().orElseThrow();
        assertEquals(4, first.getSoldCount());
        assertEquals(1, first.getMyReservedCount());
        assertEquals(2, second.getSoldCount());
        assertEquals(0, second.getMyReservedCount());

        verify(presaleOrderMapper, times(1)).selectMaps(any());
        verify(presaleOrderMapper, times(1)).selectList(any());
        verify(presaleOrderMapper, never()).selectCount(any());
    }

    private PresaleOrder record(long activityId, long orderId) {
        PresaleOrder r = new PresaleOrder();
        r.setActivityId(activityId);
        r.setOrderId(orderId);
        r.setUserId(99L);
        return r;
    }

    private Order order(long id) {
        Order o = new Order();
        o.setId(id);
        o.setStatus("CREATED");
        return o;
    }
}
