package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.GroupPageRow;
import com.fresh.dto.OrderVO;
import com.fresh.entity.Order;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 我的订单「按组聚合分页」：分页单位是账单（group_no），不是单张子单。
 * 重点保证跨店合单的两张子单永远不会被拆到两页（旧前端会因此只显示半边账单）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderGroupPagingTest {

    @Mock
    private OrderMapper orderMapper;
    @Mock
    private OrderItemMapper orderItemMapper;
    @Mock
    private RefundService refundService;
    @InjectMocks
    private OrderServiceImpl orderService;

    @BeforeAll
    static void initLambdaCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), com.fresh.entity.OrderItem.class);
    }

    @Test
    void groupOrdersAreNeverSplitAcrossPages() {
        when(orderMapper.countGroupPage(any(), any(), any())).thenReturn(2L);
        when(orderMapper.selectGroupPage(any(), any(), any(), anyLong(), anyLong()))
                .thenReturn(List.of(row("G2", 3L), row("G1", 1L)));
        // 时间升序：同组子单在 sources 中相邻，分组后按组序回放
        when(orderMapper.selectList(any())).thenReturn(List.of(
                order(1L, "F1", "G1"),
                order(2L, "F2", "G1"),
                order(3L, "F3", "G2")));

        Page<OrderVO> page = orderService.pageByUser(7L, null, null, 1L, 2L);

        assertEquals(2L, page.getTotal(), "total 应为账单数（组数），不是子单数");
        // G2 组（较新）在前；G1 的两张子单连续出现，不会有一张落到第二页
        assertEquals(List.of("F3", "F1", "F2"),
                page.getRecords().stream().map(OrderVO::getOrderNo).toList());
        verify(orderMapper).selectGroupPage(7L, null, null, 0L, 2L);
    }

    @Test
    void lastPageBeyondTotalReturnsEmptyWithoutQuerying() {
        when(orderMapper.countGroupPage(any(), any(), any())).thenReturn(10L);

        Page<OrderVO> page = orderService.pageByUser(7L, null, null, 2L, 10L);

        assertEquals(10L, page.getTotal());
        assertTrue(page.getRecords().isEmpty());
        verify(orderMapper, never()).selectGroupPage(any(), any(), any(), anyLong(), anyLong());
    }

    @Test
    void exactDivisionLastPageLoadsGroups() {
        when(orderMapper.countGroupPage(any(), any(), any())).thenReturn(20L);
        when(orderMapper.selectGroupPage(any(), any(), any(), eq(10L), eq(10L)))
                .thenReturn(List.of(row("G20", 20L)));
        when(orderMapper.selectList(any())).thenReturn(List.of(order(20L, "F20", "G20")));

        Page<OrderVO> page = orderService.pageByUser(7L, null, null, 2L, 10L);

        assertEquals(20L, page.getTotal());
        assertEquals(1, page.getRecords().size());
        assertEquals("F20", page.getRecords().get(0).getOrderNo());
        verify(orderMapper).selectGroupPage(7L, null, null, 10L, 10L);
    }

    @Test
    void singleStoreOrdersKeepOneGroupPerOrderAndFiltersForwarded() {
        // 单店铺订单 group_no 已回填为自身订单号：一组一张，分页与旧行为一致
        when(orderMapper.countGroupPage(7L, "COMPLETED", "A1")).thenReturn(1L);
        when(orderMapper.selectGroupPage(7L, "COMPLETED", "A1", 0L, 10L))
                .thenReturn(List.of(row("A1", 1L)));
        when(orderMapper.selectList(any())).thenReturn(List.of(order(1L, "A1", "A1")));

        Page<OrderVO> page = orderService.pageByUser(7L, "COMPLETED", "A1", 1L, 10L);

        assertEquals(1L, page.getTotal());
        assertEquals(1, page.getRecords().size());
        assertEquals("A1", page.getRecords().get(0).getOrderNo());
        assertEquals("A1", page.getRecords().get(0).getGroupNo());
    }

    private GroupPageRow row(String groupNo, Long maxId) {
        GroupPageRow r = new GroupPageRow();
        r.setGroupNo(groupNo);
        r.setMaxId(maxId);
        r.setMinCreatedAt(LocalDateTime.now());
        return r;
    }

    private Order order(Long id, String orderNo, String groupNo) {
        Order o = new Order();
        o.setId(id);
        o.setOrderNo(orderNo);
        o.setGroupNo(groupNo);
        o.setUserId(7L);
        o.setStatus("COMPLETED");
        o.setCreatedAt(LocalDateTime.now());
        return o;
    }
}
