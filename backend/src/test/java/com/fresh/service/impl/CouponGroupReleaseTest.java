package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.Order;
import com.fresh.entity.UserCoupon;
import com.fresh.mapper.CouponTemplateMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.UserCouponMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.RiskEventService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P1-1：合单券释放口径。
 * 修复前：券核销在最大子单，该子单单独取消即释放 → 其余子单继续享受券折扣（重复享受）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CouponGroupReleaseTest {

    @Mock
    private CouponTemplateMapper couponTemplateMapper;
    @Mock
    private UserCouponMapper userCouponMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private OrderMapper orderMapper;
    @Mock
    private RiskEventService riskEventService;
    @InjectMocks
    private CouponServiceImpl couponService;

    @BeforeAll
    static void initLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Order.class);
        TableInfoHelper.initTableInfo(assistant, UserCoupon.class);
    }

    @Test
    void singleChildCancelKeepsCouponWhileSiblingStillActive() {
        Order child = order("F2", "G1", "CANCELLED");
        when(orderMapper.selectOne(any())).thenReturn(child);
        when(orderMapper.selectList(any())).thenReturn(List.of(
                order("F1", "G1", "PAID"), child));

        couponService.releaseByOrderNo("F2");

        verify(userCouponMapper, never()).update(any(), any());
    }

    @Test
    void wholeGroupCancelledReleasesCouponOfAllChildren() {
        Order child = order("F2", "G1", "CANCELLED");
        when(orderMapper.selectOne(any())).thenReturn(child);
        when(orderMapper.selectList(any())).thenReturn(List.of(
                order("F1", "G1", "CANCELLED"), child));

        couponService.releaseByOrderNo("F2");

        ArgumentCaptor<LambdaUpdateWrapper<UserCoupon>> captor = captor();
        verify(userCouponMapper, times(2)).update(any(), captor.capture());
        // 两次释放分别指向 F1、F2：核销在最大子单 F2 上的券也能被整组取消正确归还
        assertTrue(containsOrderNo(captor.getAllValues().get(0), "F1"));
        assertTrue(containsOrderNo(captor.getAllValues().get(1), "F2"));
    }

    @Test
    void singleStoreOrderStillReleasesDirectly() {
        Order single = order("A1", "A1", "CANCELLED");
        when(orderMapper.selectOne(any())).thenReturn(single);

        couponService.releaseByOrderNo("A1");

        ArgumentCaptor<LambdaUpdateWrapper<UserCoupon>> captor = captor();
        verify(userCouponMapper, times(1)).update(any(), captor.capture());
        assertTrue(containsOrderNo(captor.getValue(), "A1"));
    }

    @Test
    void nonGroupOrderWithoutGroupNoReleasesDirectly() {
        Order single = order("A2", null, "CANCELLED");
        when(orderMapper.selectOne(any())).thenReturn(single);

        couponService.releaseByOrderNo("A2");

        verify(userCouponMapper, times(1)).update(any(), captor().capture());
    }

    @Test
    void blankOrderNoIsNoop() {
        couponService.releaseByOrderNo(" ");
        verify(orderMapper, never()).selectOne(any());
        verify(userCouponMapper, never()).update(any(), any());
    }

    private boolean containsOrderNo(LambdaUpdateWrapper<UserCoupon> wrapper, String orderNo) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs().values().stream()
                .anyMatch(v -> v != null && v.toString().equals(orderNo));
    }

    @SuppressWarnings("unchecked")
    private ArgumentCaptor<LambdaUpdateWrapper<UserCoupon>> captor() {
        return (ArgumentCaptor<LambdaUpdateWrapper<UserCoupon>>) (ArgumentCaptor<?>)
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
    }

    private Order order(String orderNo, String groupNo, String status) {
        Order o = new Order();
        o.setOrderNo(orderNo);
        o.setGroupNo(groupNo);
        o.setStatus(status);
        o.setCreatedAt(LocalDateTime.now());
        return o;
    }
}
