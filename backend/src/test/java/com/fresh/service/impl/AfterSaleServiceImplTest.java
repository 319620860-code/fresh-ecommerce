package com.fresh.service.impl;

import com.fresh.common.BizException;
import com.fresh.dto.AfterSaleApplyForm;
import com.fresh.dto.AfterSaleTicketVO;
import com.fresh.entity.AfterSaleTicket;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.mapper.AfterSaleTicketMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.NotificationService;
import com.fresh.service.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * D1 售后极速赔单测：自动通道 / 风控转人工 / 自动失败回落 / 重复申请拦截。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AfterSaleServiceImplTest {

    @Mock private AfterSaleTicketMapper ticketMapper;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private OrderService orderService;
    @Mock private NotificationService notificationService;

    private AfterSaleServiceImpl service;

    @BeforeEach
    void setUp() {
        // 纯 Mockito 单测里 MyBatis-Plus 不会扫描 Mapper，Lambda Wrapper 的实体元数据
        // 需手动注册，否则 eq(Entity::getXxx, ...) 抛 "can not find lambda cache"
        registerTableInfo(Order.class);
        registerTableInfo(OrderItem.class);
        registerTableInfo(AfterSaleTicket.class);
        service = new AfterSaleServiceImpl();
        inject(service, "ticketMapper", ticketMapper);
        inject(service, "orderMapper", orderMapper);
        inject(service, "orderItemMapper", orderItemMapper);
        inject(service, "merchantMapper", merchantMapper);
        inject(service, "orderService", orderService);
        inject(service, "notificationService", notificationService);
        inject(service, "afterSaleDays", 7);
        inject(service, "fastMaxAmount", new BigDecimal("50"));
        inject(service, "fastMaxCount7d", 3);
        inject(service, "fastMaxTotal7d", new BigDecimal("200"));
        inject(service, "slaHours", 24);
    }

    private void inject(Object target, String field, Object value) {
        try {
            java.lang.reflect.Field f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** 手动注册实体元数据（MP 3.5.8 签名：MapperBuilderAssistant） */
    private static void registerTableInfo(Class<?> clazz) {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                clazz);
    }

    private Order order(String status) {
        Order o = new Order();
        o.setId(100L);
        o.setOrderNo("O20261024001");
        o.setUserId(1L);
        o.setMerchantId(2L);
        o.setStatus(status);
        o.setPayAmount(new BigDecimal("60.00"));
        if ("COMPLETED".equals(status)) {
            o.setReceiveTime(LocalDateTime.now().minusDays(1));
        }
        return o;
    }

    private OrderItem item() {
        OrderItem it = new OrderItem();
        it.setId(500L);
        it.setOrderId(100L);
        it.setProductId(10L);
        it.setProductName("基围虾");
        it.setPrice(new BigDecimal("30.00"));
        it.setQuantity(1);
        return it;
    }

    private void stubBase(Order o, OrderItem it) {
        when(orderMapper.selectOne(any())).thenReturn(o);
        when(orderItemMapper.selectById(500L)).thenReturn(it);
        when(orderItemMapper.selectList(any())).thenReturn(List.of(it));
        Merchant m = new Merchant();
        m.setUserId(9L);
        when(merchantMapper.selectById(2L)).thenReturn(m);
        // insert 时回填 id 并捕获工单引用；selectById 返回刚落库的工单
        when(ticketMapper.insert(any(AfterSaleTicket.class))).thenAnswer(inv -> {
            AfterSaleTicket t = inv.getArgument(0);
            t.setId(1L);
            lastTicket.set(t);
            return 1;
        });
        when(ticketMapper.selectById(1L)).thenAnswer(inv -> lastTicket.get());
        // update 不回写真实 DB，单测里用参数对捕获把 set 的值同步到工单对象，
        // 使状态断言可观测（生产环境由 MySQL 完成该更新）
        when(ticketMapper.update(any(), any())).thenAnswer(inv -> {
            com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AfterSaleTicket> w =
                    inv.getArgument(1);
            AfterSaleTicket t = lastTicket.get();
            if (t != null) {
                for (Object v : w.getParamNameValuePairs().values()) {
                    String s = String.valueOf(v);
                    if ("REFUNDED".equals(s)) {
                        t.setStatus("REFUNDED");
                        t.setAutoApproved(1);
                    } else if (s.contains("已转人工处理")) {
                        t.setHandleRemark(s);
                    }
                }
            }
            return 1;
        });
    }

    private final ThreadLocal<AfterSaleTicket> lastTicket = new ThreadLocal<>();

    private AfterSaleApplyForm form(String type, String reason, List<String> evidence) {
        AfterSaleApplyForm f = new AfterSaleApplyForm();
        f.setOrderNo("O20261024001");
        f.setOrderItemId(500L);
        f.setQuantity(1);
        f.setType(type);
        f.setReason(reason);
        f.setEvidenceUrls(evidence);
        return f;
    }

    /** 低风险：凭证齐全 + 小额 → 自动审核通过并退款，工单 REFUNDED。 */
    @Test
    void lowRiskGoesThroughFastRefund() {
        Order o = order("DELIVERED");
        stubBase(o, item());
        when(ticketMapper.selectList(any())).thenReturn(List.of());

        AfterSaleTicketVO vo = service.apply(1L,
                form("QUALITY", "收到的紫薯大面积发霉，无法食用", List.of("/evidence/e_a.jpg")));

        assertEquals("REFUNDED", vo.getStatus());
        assertTrue(vo.getAutoApproved());
        assertEquals(new BigDecimal("30.00"), vo.getApplyAmount());
        // 复用了既有原子退款链路：applyRefund + auditRefund 各一次
        verify(orderService).applyRefund(eq(1L), eq("O20261024001"), anyString(), any());
        verify(orderService).auditRefund(eq(2L), eq("O20261024001"), eq(true), anyString());
        // 用户收到「已自动退款」通知
        verify(notificationService).create(eq(1L), eq("AFTER_SALE"),
                eq("售后已自动退款"), anyString(), anyString(), anyString());
        // 走了自动通道就不催商家
        verify(notificationService, never()).create(eq(9L), eq("AFTER_SALE"),
                eq("新的售后工单待处理"), anyString(), anyString(), anyString());
    }

    /** 金额超限 → 转人工（PENDING + riskFlag），通知商家。 */
    @Test
    void overAmountLimitFallsBackToManual() {
        Order o = order("DELIVERED");
        OrderItem pricey = item();
        pricey.setPrice(new BigDecimal("100.00")); // 估算 100 > 50 上限
        stubBase(o, pricey);
        when(ticketMapper.selectList(any())).thenReturn(List.of());

        AfterSaleTicketVO vo = service.apply(1L,
                form("QUALITY", "收到的商品整箱变质，无法食用", List.of("/evidence/e_b.jpg")));

        assertEquals("PENDING", vo.getStatus());
        assertFalse(vo.getAutoApproved());
        assertTrue(vo.getRiskFlag());
        verify(orderService, never()).applyRefund(any(), anyString(), anyString(), any());
        verify(notificationService).create(eq(9L), eq("AFTER_SALE"),
                eq("新的售后工单待处理"), anyString(), anyString(), anyString());
    }

    /** 无凭证 → 不走自动通道（举证是极速赔前提）。 */
    @Test
    void noEvidenceSkipsFastRefund() {
        Order o = order("DELIVERED");
        stubBase(o, item());
        when(ticketMapper.selectList(any())).thenReturn(List.of());

        AfterSaleTicketVO vo = service.apply(1L, form("QUALITY", "收到的紫薯大面积发霉，无法食用", null));

        assertEquals("PENDING", vo.getStatus());
        assertTrue(vo.getRiskFlag());
        verify(orderService, never()).applyRefund(any(), anyString(), anyString(), any());
    }

    /** 自动通道失败（如退款状态冲突）→ 工单不丢，回落人工并记录原因。 */
    @Test
    void fastRefundFailureFallsBackToManual() {
        Order o = order("DELIVERED");
        stubBase(o, item());
        when(ticketMapper.selectList(any())).thenReturn(List.of());
        doThrow(new BizException("退款状态已变更，请刷新后重试"))
                .when(orderService).auditRefund(any(), anyString(), anyBoolean(), anyString());

        AfterSaleTicketVO vo = service.apply(1L,
                form("QUALITY", "收到的紫薯大面积发霉，无法食用", List.of("/evidence/e_c.jpg")));

        assertEquals("PENDING", vo.getStatus());
        assertTrue(vo.getHandleRemark().contains("已转人工处理"));
        verify(notificationService).create(eq(9L), eq("AFTER_SALE"),
                eq("新的售后工单待处理"), anyString(), anyString(), anyString());
    }

    /** 已有退款审核中 → 拒绝重复申请。 */
    @Test
    void duplicateApplicationRejected() {
        Order o = order("DELIVERED");
        o.setRefundStatus("APPLIED");
        stubBase(o, item());

        BizException ex = assertThrows(BizException.class, () -> service.apply(1L,
                form("QUALITY", "收到的紫薯大面积发霉，无法食用", List.of("/evidence/e_d.jpg"))));
        assertTrue(ex.getMessage().contains("请勿重复申请"));
    }

    /** 已完成订单超出售后窗口 → 拒绝。 */
    @Test
    void outsideAfterSaleWindowRejected() {
        Order o = order("COMPLETED");
        o.setReceiveTime(LocalDateTime.now().minusDays(10));
        stubBase(o, item());

        BizException ex = assertThrows(BizException.class, () -> service.apply(1L,
                form("QUALITY", "收到的紫薯大面积发霉，无法食用", List.of("/evidence/e_e.jpg"))));
        assertTrue(ex.getMessage().contains("售后窗口"));
    }

    /** 未发货（PAID）订单不可申请售后：商品争议不存在，退款走整单退款/取消通道。 */
    @Test
    void paidOrderCannotApplyAftersale() {
        Order o = order("PAID");
        stubBase(o, item());

        BizException ex = assertThrows(BizException.class, () -> service.apply(1L,
                form("QUALITY", "还没发货想直接退款，未发货应走取消并退款", List.of())));
        assertTrue(ex.getMessage().contains("尚未发货"));
        // 不应创建工单、不应触发任何退款
        verify(ticketMapper, never()).insert(any(AfterSaleTicket.class));
        verify(orderService, never()).applyRefund(any(), any(), any(), any());
    }
}
