package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.UserContext;
import com.fresh.dto.SeckillActivityVO;
import com.fresh.entity.Order;
import com.fresh.entity.Product;
import com.fresh.entity.SeckillActivity;
import com.fresh.entity.SeckillOrder;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SeckillActivityMapper;
import com.fresh.mapper.SeckillOrderMapper;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * M2：秒杀活动列表 N+1 整改 —— 已售数量改一次 group by 聚合，「我的记录」改一次 IN 查询。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SeckillListAggregationTest {

    @Mock
    private SeckillActivityMapper seckillActivityMapper;
    @Mock
    private SeckillOrderMapper seckillOrderMapper;
    @Mock
    private ProductMapper productMapper;
    @Mock
    private OrderMapper orderMapper;

    @InjectMocks
    private SeckillServiceImpl service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SeckillActivity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SeckillOrder.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        UserContext.setUserId(99L);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private SeckillActivity activity(long id, long productId) {
        SeckillActivity a = new SeckillActivity();
        a.setId(id);
        a.setProductId(productId);
        a.setTitle("秒杀-" + id);
        a.setSeckillPrice(new BigDecimal("9.9"));
        a.setSeckillStock(5);
        a.setLimitPerUser(1);
        a.setStatus(1);
        a.setStartTime(LocalDateTime.now().minusHours(1));
        a.setEndTime(LocalDateTime.now().plusHours(1));
        return a;
    }

    private Product product(long id) {
        Product p = new Product();
        p.setId(id);
        p.setName("商品-" + id);
        return p;
    }

    @Test
    @DisplayName("两场活动：count 聚合一次 + 我的记录一次 IN，数量口径与逐场一致")
    void aggregatesWithoutNPlusOne() {
        when(seckillActivityMapper.selectList(any()))
                .thenReturn(List.of(activity(1L, 10L), activity(2L, 20L)));
        when(productMapper.selectBatchIds(any()))
                .thenReturn(List.of(product(10L), product(20L)));
        when(seckillOrderMapper.selectMaps(any())).thenReturn(List.of(
                Map.of("activity_id", 1L, "cnt", 3L),
                Map.of("activity_id", 2L, "cnt", 1L)));
        when(seckillOrderMapper.selectList(any())).thenReturn(List.of(
                record(1L, 111L), record(2L, 222L), record(1L, 333L)));
        when(orderMapper.selectList(any())).thenReturn(List.of(order(111L)));

        List<SeckillActivityVO> vos = service.listActivities();

        SeckillActivityVO first = vos.stream().filter(v -> v.getId() == 1L).findFirst().orElseThrow();
        SeckillActivityVO second = vos.stream().filter(v -> v.getId() == 2L).findFirst().orElseThrow();
        assertEquals(3, first.getSoldCount());
        assertEquals(1, first.getMyKilledCount());
        assertEquals(1, second.getSoldCount());
        assertEquals(0, second.getMyKilledCount());

        verify(seckillOrderMapper, times(1)).selectMaps(any());
        verify(seckillOrderMapper, times(1)).selectList(any());
        verify(seckillOrderMapper, never()).selectCount(any());
        assertTrue(true);
    }

    private SeckillOrder record(long activityId, long orderId) {
        SeckillOrder r = new SeckillOrder();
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
