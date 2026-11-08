package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.Order;
import com.fresh.entity.OrderGroup;
import com.fresh.mapper.OrderGroupMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.OrderStateMachine;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P1-3：合单超时逐子单取消后，order_group 必须跟随变 CLOSED。
 * 修复前：组状态永远停在 CREATED。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderGroupStatusFollowTest {

    @Mock
    private OrderMapper orderMapper;
    @Mock
    private OrderGroupMapper orderGroupMapper;
    @Mock
    private OrderStateMachine orderStateMachine;

    @BeforeAll
    static void initLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Order.class);
        TableInfoHelper.initTableInfo(assistant, OrderGroup.class);
    }

    @Test
    void closesGroupWhenAllChildrenCancelled() throws Exception {
        OrderServiceImpl service = newService();
        Order child = child("F2", "CANCELLED");
        when(orderGroupMapper.selectOne(any())).thenReturn(group(OrderGroup.STATUS_CREATED));
        when(orderMapper.selectList(any())).thenReturn(List.of(
                child("F1", "CANCELLED"), child("F2", "CANCELLED")));

        invoke(service, child);

        verify(orderStateMachine).closeGroupCreated(any(OrderGroup.class), anyString(), any(LocalDateTime.class));
    }

    @Test
    void keepsGroupCreatedWhenSiblingStillAlive() throws Exception {
        OrderServiceImpl service = newService();
        Order child = child("F1", "CANCELLED");
        when(orderGroupMapper.selectOne(any())).thenReturn(group(OrderGroup.STATUS_CREATED));
        when(orderMapper.selectList(any())).thenReturn(List.of(
                child("F1", "CANCELLED"), child("F2", "CREATED")));

        invoke(service, child);

        verify(orderStateMachine, never()).closeGroupCreated(any(), anyString(), any());
    }

    @Test
    void ignoresPaidOrClosedGroup() throws Exception {
        OrderServiceImpl service = newService();
        Order child = child("F1", "CANCELLED");
        when(orderGroupMapper.selectOne(any())).thenReturn(group(OrderGroup.STATUS_PAID));
        when(orderMapper.selectList(any())).thenReturn(List.of(child("F1", "CANCELLED")));

        invoke(service, child);

        verify(orderStateMachine, never()).closeGroupCreated(any(), anyString(), any());
    }

    @Test
    void nonGroupChildDoesNothing() throws Exception {
        OrderServiceImpl service = newService();
        Order child = new Order();
        child.setOrderNo("A1");
        child.setGroupNo("A1");
        child.setStatus("CANCELLED");

        invoke(service, child);

        verify(orderGroupMapper, never()).selectOne(any());
    }

    private OrderServiceImpl newService() throws Exception {
        OrderServiceImpl service = new OrderServiceImpl();
        set(service, "orderMapper", orderMapper);
        set(service, "orderGroupMapper", orderGroupMapper);
        set(service, "orderStateMachine", orderStateMachine);
        return service;
    }

    private void invoke(OrderServiceImpl service, Order order) throws Exception {
        Method m = OrderServiceImpl.class.getDeclaredMethod(
                "closeGroupIfAllChildrenCancelled", Order.class);
        m.setAccessible(true);
        m.invoke(service, order);
    }

    private void set(Object target, String field, Object value) throws Exception {
        Field f = OrderServiceImpl.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    private Order child(String orderNo, String status) {
        Order o = new Order();
        o.setOrderNo(orderNo);
        o.setGroupNo("G1");
        o.setStatus(status);
        return o;
    }

    private OrderGroup group(String status) {
        OrderGroup g = new OrderGroup();
        g.setId(10L);
        g.setGroupNo("G1");
        g.setStatus(status);
        return g;
    }
}
