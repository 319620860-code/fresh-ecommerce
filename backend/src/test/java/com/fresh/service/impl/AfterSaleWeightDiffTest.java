package com.fresh.service.impl;

import com.fresh.common.BizException;
import com.fresh.dto.AfterSaleApplyForm;
import com.fresh.dto.AfterSaleTicketVO;
import com.fresh.entity.AfterSaleTicket;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.mapper.AfterSaleTicketMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * D2 规格透明 + 缺重自动补差单测：
 * 超容忍自动补差（compensate 精准退款）/ 容忍内关单 / 金额超限转人工 /
 * 未填实重拦截 / 用户实测优先于商家称重。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AfterSaleWeightDiffTest {

    @Mock private AfterSaleTicketMapper ticketMapper;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private ProductMapper productMapper;
    @Mock private OrderService orderService;
    @Mock private NotificationService notificationService;

    private AfterSaleServiceImpl service;

    private final ThreadLocal<AfterSaleTicket> lastTicket = new ThreadLocal<>();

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
        inject(service, "productMapper", productMapper);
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

    private static void registerTableInfo(Class<?> clazz) {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                clazz);
    }

    private Order order() {
        Order o = new Order();
        o.setId(100L);
        o.setOrderNo("O20261024002");
        o.setUserId(1L);
        o.setMerchantId(2L);
        o.setStatus("DELIVERED");
        o.setPayAmount(new BigDecimal("30.00"));
        return o;
    }

    /** 标重 600g、允许偏差 5% → 补差阈值 570g；单价 ¥30 */
    private OrderItem item() {
        OrderItem it = new OrderItem();
        it.setId(500L);
        it.setOrderId(100L);
        it.setProductId(10L);
        it.setProductName("基围虾 600g");
        it.setPrice(new BigDecimal("30.00"));
        it.setQuantity(1);
        return it;
    }

    private Product product(Integer specWeight, String tolerance) {
        Product p = new Product();
        p.setId(10L);
        p.setName("基围虾 600g");
        p.setSpecWeight(specWeight);
        p.setWeightTolerance(tolerance == null ? null : new BigDecimal(tolerance));
        return p;
    }

    private void stubBase(Order o, OrderItem it, Product p) {
        when(orderMapper.selectOne(any())).thenReturn(o);
        when(orderItemMapper.selectById(500L)).thenReturn(it);
        when(orderItemMapper.selectList(any())).thenReturn(List.of(it));
        when(productMapper.selectById(10L)).thenReturn(p);
        // 赔付余量（未提交功能 compensableRemaining）：桩为订单实付 60.00，30.00 申请额不被封顶
        when(orderService.compensableRemaining(any())).thenReturn(new BigDecimal("60.00"));
        Merchant m = new Merchant();
        m.setUserId(9L);
        when(merchantMapper.selectById(2L)).thenReturn(m);
        when(ticketMapper.insert(any(AfterSaleTicket.class))).thenAnswer(inv -> {
            AfterSaleTicket t = inv.getArgument(0);
            t.setId(1L);
            lastTicket.set(t);
            return 1;
        });
        when(ticketMapper.selectById(1L)).thenAnswer(inv -> lastTicket.get());
        // update 参数对捕获：把 set 的值同步到工单对象，使状态断言可观测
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
                    } else if ("CLOSED".equals(s)) {
                        t.setStatus("CLOSED");
                    } else if (s.contains("无需补差")) {
                        t.setHandleRemark(s);
                    } else if (s.contains("已转人工处理")) {
                        t.setHandleRemark(s);
                    }
                }
            }
            return 1;
        });
    }

    private AfterSaleApplyForm form(Integer actualWeight, List<String> evidence) {
        AfterSaleApplyForm f = new AfterSaleApplyForm();
        f.setOrderNo("O20261024002");
        f.setOrderItemId(500L);
        f.setQuantity(1);
        f.setType("WEIGHT");
        f.setReason("称了一下只有 540g，比标重的 600g 明显少");
        f.setEvidenceUrls(evidence);
        f.setActualWeight(actualWeight);
        return f;
    }

    /** 实重 540g < 阈值 570g：补差 = 30 × (570-540)/600 = ¥1.50，走 compensate 精准退款。 */
    @Test
    void shortageBeyondToleranceAutoCompensates() {
        Order o = order();
        stubBase(o, item(), product(600, "0.05"));
        when(ticketMapper.selectList(any())).thenReturn(List.of());
        when(orderService.compensate(eq(1L), eq("O20261024002"), anyString(),
                any(BigDecimal.class))).thenReturn("RCOMP001");

        AfterSaleTicketVO vo = service.apply(1L, form(540, List.of("/evidence/w_a.jpg")));

        assertEquals("REFUNDED", vo.getStatus());
        assertTrue(vo.getAutoApproved());
        assertEquals(new BigDecimal("1.50"), vo.getRefundDiff());
        assertEquals(600, vo.getSpecWeight());
        assertEquals(540, vo.getActualWeight());
        // 走精准补偿，而非整单退款
        verify(orderService).compensate(eq(1L), eq("O20261024002"), anyString(),
                eq(new BigDecimal("1.50")));
        verify(orderService, never()).applyRefund(any(), anyString(), anyString(), any(), any());
        verify(orderService, never()).auditRefund(any(), anyString(), anyBoolean(), anyString());
        verify(notificationService).create(eq(1L), eq("AFTER_SALE"),
                eq("缺重补差已到账"), anyString(), anyString(), anyString());
    }

    /** 实重 580g ≥ 阈值 570g：在允许偏差内，工单直接关闭，不退款。 */
    @Test
    void shortageWithinToleranceClosesTicket() {
        Order o = order();
        stubBase(o, item(), product(600, "0.05"));
        when(ticketMapper.selectList(any())).thenReturn(List.of());

        AfterSaleTicketVO vo = service.apply(1L, form(580, List.of("/evidence/w_b.jpg")));

        assertEquals("CLOSED", vo.getStatus());
        assertTrue(vo.getHandleRemark().contains("无需补差"));
        verify(orderService, never()).compensate(any(), anyString(), anyString(), any());
    }

    /** 未配置允许偏差（null 视为 0）：实重 590g < 标重 600g 即补差 = 30 × 10/600 = ¥0.50。 */
    @Test
    void missingToleranceTreatsAsZero() {
        Order o = order();
        stubBase(o, item(), product(600, null));
        when(ticketMapper.selectList(any())).thenReturn(List.of());
        when(orderService.compensate(eq(1L), eq("O20261024002"), anyString(),
                any(BigDecimal.class))).thenReturn("RCOMP002");

        AfterSaleTicketVO vo = service.apply(1L, form(590, List.of("/evidence/w_c.jpg")));

        assertEquals("REFUNDED", vo.getStatus());
        assertEquals(new BigDecimal("0.50"), vo.getRefundDiff());
    }

    /**
     * 两件装：实重读数记的是整行（2×600g 标重、实测 1100g）。
     * 基准若是单件标重，阈值只有 600g，1100g 直接判「不缺重」——多件订单永远拿不到补差。
     * 正确口径：阈值 = 600×2 = 1200g，缺 100g → 30×2 × 100/1200 = ¥5.00。
     */
    @Test
    void multiPieceLineUsesSpecTimesQuantityAsBase() {
        Order o = order();
        OrderItem two = item();
        two.setQuantity(2);
        stubBase(o, two, product(600, null));
        when(ticketMapper.selectList(any())).thenReturn(List.of());
        when(orderService.compensate(eq(1L), eq("O20261024002"), anyString(),
                any(BigDecimal.class))).thenReturn("RCOMP003");

        AfterSaleApplyForm f = form(1100, List.of("/evidence/w_multi.jpg"));
        f.setQuantity(2);
        AfterSaleTicketVO vo = service.apply(1L, f);

        assertEquals("REFUNDED", vo.getStatus());
        assertEquals(new BigDecimal("5.00"), vo.getRefundDiff());
    }

    /** 单价 ¥2000：补差 = 2000 × 30/600 = ¥100 > 上限 50 → 转人工。 */
    @Test
    void compensationOverLimitGoesManual() {
        Order o = order();
        OrderItem pricey = item();
        pricey.setPrice(new BigDecimal("2000.00"));
        stubBase(o, pricey, product(600, "0.05"));
        when(ticketMapper.selectList(any())).thenReturn(List.of());

        AfterSaleTicketVO vo = service.apply(1L, form(540, List.of("/evidence/w_d.jpg")));

        assertEquals("PENDING", vo.getStatus());
        assertTrue(vo.getRiskFlag());
        verify(orderService, never()).compensate(any(), anyString(), anyString(), any());
        verify(notificationService).create(eq(9L), eq("AFTER_SALE"),
                eq("新的售后工单待处理"), anyString(), anyString(), anyString());
    }

    /** 用户未填实重、商家拣货也未称重 → 拦截并提示补充。 */
    @Test
    void missingActualWeightRejected() {
        Order o = order();
        stubBase(o, item(), product(600, "0.05"));
        when(ticketMapper.selectList(any())).thenReturn(List.of());

        BizException ex = assertThrows(BizException.class,
                () -> service.apply(1L, form(null, List.of("/evidence/w_e.jpg"))));
        assertTrue(ex.getMessage().contains("实测实重"));
        verify(ticketMapper, never()).insert(any(AfterSaleTicket.class));
    }

    /** 商家称重（545g）与用户填报（540g）偏差 0.9% 在容差内：以商家称重为准，补差 = 30 × 25/600 = ¥1.25。 */
    @Test
    void merchantWeighingAuthoritativeWithinDeviation() {
        Order o = order();
        OrderItem weighed = item();
        weighed.setActualWeight(545);
        stubBase(o, weighed, product(600, "0.05"));
        when(ticketMapper.selectList(any())).thenReturn(List.of());
        when(orderService.compensate(eq(1L), eq("O20261024002"), anyString(),
                any(BigDecimal.class))).thenReturn("RCOMP003");

        AfterSaleTicketVO vo = service.apply(1L, form(540, List.of("/evidence/w_f.jpg")));

        assertEquals("REFUNDED", vo.getStatus());
        assertEquals(545, vo.getActualWeight());
        assertEquals(new BigDecimal("1.25"), vo.getRefundDiff());
        verify(orderService).compensate(eq(1L), eq("O20261024002"), anyString(),
                eq(new BigDecimal("1.25")));
    }

    /** 商家称重 590g、用户填报 540g 偏差 8.5% > 5%：证据冲突，即使商家称重达标也转人工。 */
    @Test
    void disputedWeightGoesManualEvenIfMerchantWeightPasses() {
        Order o = order();
        OrderItem weighed = item();
        weighed.setActualWeight(590);
        stubBase(o, weighed, product(600, "0.05"));
        when(ticketMapper.selectList(any())).thenReturn(List.of());

        AfterSaleTicketVO vo = service.apply(1L, form(540, List.of("/evidence/w_g.jpg")));

        assertEquals("PENDING", vo.getStatus());
        assertTrue(vo.getRiskFlag());
        assertTrue(vo.getHandleRemark().contains("偏差超过 5%"));
        verify(orderService, never()).compensate(any(), anyString(), anyString(), any());
        verify(notificationService).create(eq(9L), eq("AFTER_SALE"),
                eq("新的售后工单待处理"), anyString(), anyString(), anyString());
    }

    /** 商家未称重且用户未上传凭证：金额无法交叉核验，转人工。 */
    @Test
    void unweighedWithoutEvidenceGoesManual() {
        Order o = order();
        stubBase(o, item(), product(600, "0.05"));
        when(ticketMapper.selectList(any())).thenReturn(List.of());

        AfterSaleTicketVO vo = service.apply(1L, form(540, List.of()));

        assertEquals("PENDING", vo.getStatus());
        assertTrue(vo.getRiskFlag());
        assertTrue(vo.getHandleRemark().contains("未上传凭证"));
        verify(orderService, never()).compensate(any(), anyString(), anyString(), any());
    }

    /** 同一收货手机号换账号索赔：7 日额度按收货人聚合，已达 3 次 → 转人工。 */
    @Test
    void sameReceiverPhoneSharesFastQuota() {
        Order o = order();
        o.setReceiverPhone("13800000000");
        stubBase(o, item(), product(600, "0.05"));
        Order siblingOrder = new Order();
        siblingOrder.setId(200L);
        siblingOrder.setUserId(3L);
        siblingOrder.setReceiverPhone("13800000000");
        when(orderMapper.selectList(any())).thenReturn(List.of(siblingOrder));
        when(ticketMapper.selectList(any())).thenReturn(
                List.of(), List.of(), List.of(siblingTicket(201L), siblingTicket(202L), siblingTicket(203L)));

        AfterSaleTicketVO vo = service.apply(1L, form(540, List.of("/evidence/w_h.jpg")));

        assertEquals("PENDING", vo.getStatus());
        assertTrue(vo.getRiskFlag());
        assertTrue(vo.getHandleRemark().contains("次数已达上限"));
        verify(orderService, never()).compensate(any(), anyString(), anyString(), any());
    }

    private AfterSaleTicket siblingTicket(long orderId) {
        AfterSaleTicket t = new AfterSaleTicket();
        t.setId(orderId);
        t.setOrderId(orderId);
        t.setUserId(3L);
        t.setAutoApproved(1);
        t.setApplyAmount(new BigDecimal("1.00"));
        t.setCreatedAt(LocalDateTime.now().minusDays(1));
        return t;
    }
}
