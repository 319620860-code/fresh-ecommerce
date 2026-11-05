package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.BizException;
import com.fresh.dto.GroupCancelVO;
import com.fresh.entity.Order;
import com.fresh.entity.OrderGroup;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Payment;
import com.fresh.mapper.OrderGroupMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.service.AlipayGatewayService;
import com.fresh.service.CouponService;
import com.fresh.service.MemberService;
import com.fresh.service.OrderStateMachine;
import com.fresh.service.ParticipationCleaner;
import com.fresh.service.RiderCapacityService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 跨店合单「取消整组」：一次取消回补一次、重复取消幂等、子单单张取消被拒、单店行为不回归。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderGroupCancelTest {

    @Mock
    private OrderMapper orderMapper;
    @Mock
    private OrderGroupMapper orderGroupMapper;
    @Mock
    private OrderItemMapper orderItemMapper;
    @Mock
    private PaymentMapper paymentMapper;
    @Mock
    private CouponService couponService;
    @Mock
    private MemberService memberService;
    @Mock
    private ParticipationCleaner participationCleaner;
    @Mock
    private RiderCapacityService riderCapacityService;
    @Mock
    private AlipayGatewayService alipayGatewayService;
    @InjectMocks
    private OrderServiceImpl orderService;

    @BeforeAll
    static void initLambdaCache() {
        // LambdaQueryWrapper 依赖 TableInfo 缓存（纯单元测试无 Spring 上下文，需手动注册）
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), OrderGroup.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), OrderItem.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Payment.class);
    }

    @BeforeEach
    void injectStateMachine() throws Exception {
        OrderStateMachine stateMachine = new OrderStateMachine(orderMapper, orderGroupMapper);
        java.lang.reflect.Field f = OrderServiceImpl.class.getDeclaredField("orderStateMachine");
        f.setAccessible(true);
        f.set(orderService, stateMachine);
        RefundService refundService = new RefundService();
        java.lang.reflect.Field rf = RefundService.class.getDeclaredField("orderItemMapper");
        rf.setAccessible(true);
        rf.set(refundService, orderItemMapper);
        java.lang.reflect.Field ff = OrderServiceImpl.class.getDeclaredField("refundService");
        ff.setAccessible(true);
        ff.set(orderService, refundService);
    }

    @Test
    void cancelGroupCancelsAllChildrenAndRestoresAssetsExactlyOnce() {
        OrderGroup group = group(OrderGroup.STATUS_CREATED);
        when(orderGroupMapper.selectOne(any())).thenReturn(group);
        // 券只在最大子单 F2 核销；积分按 60/40 分摊，两张分别回退、合计恰好等于整组一次
        when(orderMapper.selectList(any())).thenReturn(List.of(
                child(1L, "F1", 60), child(2L, "F2", 40)));
        when(orderGroupMapper.update(any(), any())).thenReturn(1);
        when(orderMapper.update(any(), any())).thenReturn(1);
        when(paymentMapper.selectOne(any())).thenReturn(null);

        GroupCancelVO result = orderService.cancelGroup(7L, "G1", "用户取消合单");

        // 首次取消：alreadyClosed=false，文案明确「已取消」
        assertEquals(Boolean.FALSE, result.getAlreadyClosed());
        assertTrue(result.getMessage().contains("整单已取消"));
        assertEquals("G1", result.getGroupNo());

        // 两张子单各取消一次（CAS 置 CANCELLED），组也只关闭一次
        verify(orderMapper, times(2)).update(any(), any());
        verify(orderGroupMapper, times(1)).update(any(), any());
        // 券释放：只核销在 F2，取消链路对每张子单各调一次（非核销单查无记录，不会重复归还）
        verify(couponService).releaseByOrderNo("F1");
        verify(couponService).releaseByOrderNo("F2");
        // 积分回补总量守恒：60 + 40 = 100（整组只花了一次 100）
        verify(memberService).refundPoints(7L, 60, "F1");
        verify(memberService).refundPoints(7L, 40, "F2");
        // 名额与骑手运力也按子单各释放一次
        verify(participationCleaner, times(2)).releaseByOrderId(anyLong());
        verify(riderCapacityService, times(2)).release(any());

        // 组级 CAS 真正写入 CLOSED + USER_CANCEL
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<OrderGroup>> captor =
                (ArgumentCaptor<LambdaUpdateWrapper<OrderGroup>>) (ArgumentCaptor<?>)
                        ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(orderGroupMapper).update(isNull(), captor.capture());
        LambdaUpdateWrapper<OrderGroup> wrapper = captor.getValue();
        String sql = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(sql.contains("status"), "组级 CAS 应以 status 作为条件");
        assertTrue(params.containsValue(OrderGroup.STATUS_CLOSED), "组应置为 CLOSED");
        assertTrue(params.containsValue(OrderGroup.CLOSE_REASON_USER_CANCEL), "关闭原因应为 USER_CANCEL");
    }

    @Test
    void cancelGroupIsIdempotentWhenAlreadyClosed() {
        when(orderGroupMapper.selectOne(any())).thenReturn(group(OrderGroup.STATUS_CLOSED));

        GroupCancelVO result = orderService.cancelGroup(7L, "G1", "用户取消合单");

        // 重复取消：返回明确提示（alreadyClosed=true + 「该账单已取消」文案），而非静默成功
        assertEquals(Boolean.TRUE, result.getAlreadyClosed());
        assertTrue(result.getMessage().contains("该账单已取消"),
                "第二次取消必须给前端可展示的提示文案");
        // 已关闭直接返回：不查子单、不改状态、不回补第二次
        verify(orderMapper, never()).selectList(any());
        verify(orderMapper, never()).update(any(), any());
        verify(orderGroupMapper, never()).update(any(), any());
        verify(couponService, never()).releaseByOrderNo(anyString());
        verify(memberService, never()).refundPoints(anyLong(), anyInt(), anyString());
    }

    @Test
    void cancelGroupRejectedWhenGroupPaid() {
        when(orderGroupMapper.selectOne(any())).thenReturn(group(OrderGroup.STATUS_PAID));

        BizException ex = assertThrows(BizException.class,
                () -> orderService.cancelGroup(7L, "G1", "用户取消合单"));
        assertTrue(ex.getMessage().contains("已支付"), "已支付账单应引导按店铺退款");
        verify(orderMapper, never()).update(any(), any());
    }

    @Test
    void cancelGroupRejectedWhenAnyChildPaid() {
        when(orderGroupMapper.selectOne(any())).thenReturn(group(OrderGroup.STATUS_CREATED));
        when(orderMapper.selectList(any())).thenReturn(List.of(
                child(1L, "F1", 0), paidChild(2L, "F2")));

        BizException ex = assertThrows(BizException.class,
                () -> orderService.cancelGroup(7L, "G1", "用户取消合单"));
        assertTrue(ex.getMessage().contains("支付成功"), "混入已支付子单必须明确拒绝");
        // 校验在组 CAS 之前：不允许先把组关掉再发现子单已支付
        verify(orderGroupMapper, never()).update(any(), any());
        verify(orderMapper, never()).update(any(), any());
    }

    @Test
    void singleChildCancelOfGroupOrderIsRejected() {
        Order child = child(1L, "F1", 0);
        when(orderMapper.selectOne(any())).thenReturn(child);

        BizException ex = assertThrows(BizException.class,
                () -> orderService.cancel(7L, "F1", "用户取消"));
        assertEquals("该订单属于合单，请取消整单", ex.getMessage());
        verify(orderMapper, never()).update(any(), any());
    }

    @Test
    void singleStoreOrderCancelStillWorks() {
        // 单店铺订单 group_no 回填为自身订单号 → 不被合单拦截，维持原有单张取消
        Order single = child(1L, "A1", 0);
        single.setGroupNo("A1");
        when(orderMapper.selectOne(any())).thenReturn(single);
        when(orderMapper.update(any(), any())).thenReturn(1);
        when(paymentMapper.selectOne(any())).thenReturn(null);

        orderService.cancel(7L, "A1", "用户取消");

        verify(orderMapper, times(1)).update(any(), any());
        verify(couponService).releaseByOrderNo("A1");
    }

    private OrderGroup group(String status) {
        OrderGroup g = new OrderGroup();
        g.setId(100L);
        g.setGroupNo("G1");
        g.setUserId(7L);
        g.setMerchantCount(2);
        g.setTotalAmount(new BigDecimal("100.00"));
        g.setPayAmount(new BigDecimal("100.00"));
        g.setStatus(status);
        g.setCreateTime(LocalDateTime.now());
        return g;
    }

    private Order child(Long id, String orderNo, int pointsUsed) {
        Order o = new Order();
        o.setId(id);
        o.setOrderNo(orderNo);
        o.setGroupNo("G1");
        o.setUserId(7L);
        o.setMerchantId(id);
        o.setStatus("CREATED");
        o.setPointsUsed(pointsUsed);
        o.setCreatedAt(LocalDateTime.now());
        return o;
    }

    private Order paidChild(Long id, String orderNo) {
        Order o = child(id, orderNo, 0);
        o.setStatus("PAID");
        return o;
    }
}
