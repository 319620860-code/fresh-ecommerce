package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.BizException;
import com.fresh.entity.Invoice;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.OrderRefund;
import com.fresh.entity.OrderRefundItem;
import com.fresh.entity.Payment;
import com.fresh.entity.Product;
import com.fresh.entity.SalesDaily;
import com.fresh.entity.User;
import com.fresh.mapper.InvoiceMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.OrderRefundItemMapper;
import com.fresh.mapper.OrderRefundMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.AlipayGatewayService;
import com.fresh.service.BatchStockService;
import com.fresh.service.CouponService;
import com.fresh.service.MemberService;
import com.fresh.service.MerchantFundService;
import com.fresh.service.NotificationService;
import com.fresh.service.OrderStateMachine;
import com.fresh.service.ParticipationCleaner;
import com.fresh.service.RiderCapacityService;
import com.fresh.service.StockLogService;
import com.fresh.service.WechatPayGatewayService;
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

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P0：跨店合单退款链路。
 *
 * <p>修复前：非首子单按 order_id 查不到组支付单（抛「未找到成功支付记录」）；
 * 首子单退款把整组支付单直接置 REFUNDED，但 refund_amount 只加该子单金额。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RefundGroupPaymentTest {

    @Mock
    private OrderMapper orderMapper;
    @Mock
    private OrderItemMapper orderItemMapper;
    @Mock
    private OrderRefundMapper orderRefundMapper;
    @Mock
    private OrderRefundItemMapper orderRefundItemMapper;
    @Mock
    private PaymentMapper paymentMapper;
    @Mock
    private ProductMapper productMapper;
    @Mock
    private SalesDailyMapper salesDailyMapper;
    @Mock
    private InvoiceMapper invoiceMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private AlipayGatewayService alipayGatewayService;
    @Mock
    private WechatPayGatewayService wechatPayGatewayService;
    @Mock
    private StockLogService stockLogService;
    @Mock
    private BatchStockService batchStockService;
    @Mock
    private CouponService couponService;
    @Mock
    private MemberService memberService;
    @Mock
    private MerchantFundService merchantFundService;
    @Mock
    private NotificationService notificationService;
    @Mock
    private ParticipationCleaner participationCleaner;
    @Mock
    private RiderCapacityService riderCapacityService;
    @Mock
    private OrderStateMachine orderStateMachine;

    @InjectMocks
    private RefundService refundService;

    @BeforeAll
    static void initLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Order.class);
        TableInfoHelper.initTableInfo(assistant, OrderItem.class);
        TableInfoHelper.initTableInfo(assistant, OrderRefund.class);
        TableInfoHelper.initTableInfo(assistant, OrderRefundItem.class);
        TableInfoHelper.initTableInfo(assistant, Payment.class);
        TableInfoHelper.initTableInfo(assistant, Product.class);
        TableInfoHelper.initTableInfo(assistant, SalesDaily.class);
        TableInfoHelper.initTableInfo(assistant, Invoice.class);
        TableInfoHelper.initTableInfo(assistant, User.class);
    }

    @Test
    void nonFirstChildRefundLocatesGroupPaymentByGroupNo() throws Exception {
        Order childB = groupChild(2L, "F2", new BigDecimal("100.00"));
        Payment groupPayment = groupPayment(new BigDecimal("200.00"), "SUCCESS", 0);
        stubPaymentByGroupOnly(groupPayment);

        Payment paidAfter = groupPayment(new BigDecimal("200.00"), "PARTIALLY_REFUNDED", 0);
        paidAfter.setRefundAmount(new BigDecimal("100.00"));
        when(paymentMapper.selectById(200L)).thenReturn(paidAfter);
        stubNonPaymentSideEffects();

        invokePrivate("executeRefundCore",
                new Class[]{Order.class, String.class, BigDecimal.class, LocalDateTime.class,
                        String.class, boolean.class},
                childB, "R2", new BigDecimal("100.00"), LocalDateTime.now(), null, false);

        // 支付单更新必须落在组支付单 id 上，而不是按 order_id（子单 B 根本没有支付单）
        LambdaUpdateWrapper<Payment> accumulate = captureFirstPaymentUpdate();
        String sql = accumulate.getSqlSegment(); // 条件参数是惰性注册的，必须先取 SQL 段
        assertTrue(accumulate.getParamNameValuePairs().containsValue(200L),
                "合单子单退款必须更新组支付单（group_no 定位），实际参数="
                        + accumulate.getParamNameValuePairs() + "，SQL=" + sql);
        assertTrue(accumulate.getSqlSet().contains("refund_amount"),
                "refund_amount 必须按本次子单金额累加");
    }

    @Test
    void firstChildPartialRefundKeepsGroupPaymentPartiallyRefunded() throws Exception {
        Order childA = groupChild(1L, "F1", new BigDecimal("100.00"));
        Payment groupPayment = groupPayment(new BigDecimal("200.00"), "SUCCESS", 0);
        stubPaymentByGroupOnly(groupPayment);
        Payment paidAfter = groupPayment(new BigDecimal("200.00"), "PARTIALLY_REFUNDED", 0);
        paidAfter.setRefundAmount(new BigDecimal("100.00"));
        when(paymentMapper.selectById(200L)).thenReturn(paidAfter);
        stubNonPaymentSideEffects();

        invokePrivate("executeRefundCore",
                new Class[]{Order.class, String.class, BigDecimal.class, LocalDateTime.class,
                        String.class, boolean.class},
                childA, "R1", new BigDecimal("100.00"), LocalDateTime.now(), null, false);

        // 二次更新（终态判定）必须写 PARTIALLY_REFUNDED，不能把整组置 REFUNDED
        ArgumentCaptor<LambdaUpdateWrapper<Payment>> captor = paymentCaptor();
        verify(paymentMapper, org.mockito.Mockito.times(2)).update(any(), captor.capture());
        LambdaUpdateWrapper<Payment> statusUpdate = captor.getAllValues().get(1);
        assertTrue(statusUpdate.getParamNameValuePairs().containsValue("PARTIALLY_REFUNDED"),
                "仅退一个子单时支付单应为中间态 PARTIALLY_REFUNDED");
        assertTrue(!statusUpdate.getParamNameValuePairs().containsValue("REFUNDED"),
                "未整组退完不得置 REFUNDED");
    }

    @Test
    void lastChildRefundMarksGroupPaymentRefunded() throws Exception {
        Order childB = groupChild(2L, "F2", new BigDecimal("100.00"));
        Payment groupPayment = groupPayment(new BigDecimal("200.00"), "PARTIALLY_REFUNDED", 100);
        stubPaymentByGroupOnly(groupPayment);
        Payment paidAfter = groupPayment(new BigDecimal("200.00"), "PARTIALLY_REFUNDED", 0);
        paidAfter.setRefundAmount(new BigDecimal("200.00"));
        when(paymentMapper.selectById(200L)).thenReturn(paidAfter);
        stubNonPaymentSideEffects();

        invokePrivate("executeRefundCore",
                new Class[]{Order.class, String.class, BigDecimal.class, LocalDateTime.class,
                        String.class, boolean.class},
                childB, "R3", new BigDecimal("100.00"), LocalDateTime.now(), null, false);

        ArgumentCaptor<LambdaUpdateWrapper<Payment>> captor = paymentCaptor();
        verify(paymentMapper, org.mockito.Mockito.times(2)).update(any(), captor.capture());
        assertTrue(captor.getAllValues().get(1).getParamNameValuePairs().containsValue("REFUNDED"),
                "整组累计退款达到支付额后才置 REFUNDED");
    }

    @Test
    void repeatRefundOnAlreadyRefundedGroupPaymentIsRejected() throws Exception {
        Order childB = groupChild(2L, "F2", new BigDecimal("100.00"));
        // 组支付单已是 REFUNDED → 定位器不再返回它，重复退款必须在支付单 CAS 处被拦下
        when(paymentMapper.selectOne(any())).thenReturn(null);
        stubNonPaymentSideEffects();

        BizException ex = assertThrows(BizException.class, () -> invokePrivate("executeRefundCore",
                new Class[]{Order.class, String.class, BigDecimal.class, LocalDateTime.class,
                        String.class, boolean.class},
                childB, "R4", new BigDecimal("100.00"), LocalDateTime.now(), null, false));

        assertTrue(ex.getMessage().contains("未找到该订单的成功支付记录"));
        verify(paymentMapper, never()).update(any(), any());
    }

    @Test
    void partialRefundOnNonFirstChildAlsoUsesGroupPayment() throws Exception {
        Order childB = groupChild(2L, "F2", new BigDecimal("100.00"));
        Payment groupPayment = groupPayment(new BigDecimal("200.00"), "SUCCESS", 0);
        stubPaymentByGroupOnly(groupPayment);
        Payment paidAfter = groupPayment(new BigDecimal("200.00"), "PARTIALLY_REFUNDED", 0);
        paidAfter.setRefundAmount(new BigDecimal("30.00"));
        when(paymentMapper.selectById(200L)).thenReturn(paidAfter);
        when(orderRefundMapper.update(any(), any())).thenReturn(1);
        when(orderRefundItemMapper.selectList(any())).thenReturn(List.of());

        OrderRefund refund = new OrderRefund();
        refund.setId(9L);
        refund.setOrderId(2L);
        refund.setRefundNo("R5");
        refund.setAmount(new BigDecimal("30.00"));
        refund.setKind("PARTIAL");

        invokePrivate("executePartialRefund",
                new Class[]{Order.class, OrderRefund.class, String.class, boolean.class},
                childB, refund, "部分退款", false);

        LambdaUpdateWrapper<Payment> accumulate = captureFirstPaymentUpdate();
        accumulate.getSqlSegment(); // 条件参数是惰性注册的，必须先取 SQL 段
        assertTrue(accumulate.getParamNameValuePairs().containsValue(200L),
                "部分退款同样必须更新组支付单，实际参数=" + accumulate.getParamNameValuePairs());
    }

    @Test
    void compensableRemainingForGroupChildIgnoresSharedPaymentTotal() {
        Order childB = groupChild(2L, "F2", new BigDecimal("100.00"));
        childB.setPartialRefundAmount(new BigDecimal("40.00"));
        childB.setRefundStatus("PARTIAL_REFUNDED");
        when(orderMapper.selectById(2L)).thenReturn(childB);
        // 组支付单被整组共享：refund_amount=100 属于其它子单，不能算到 B 头上
        when(paymentMapper.selectList(any())).thenAnswer(inv -> {
            Wrapper<?> w = inv.getArgument(0);
            String sql = w instanceof LambdaQueryWrapper ? w.getSqlSegment() : "";
            boolean compQuery = w instanceof LambdaQueryWrapper
                    && ((LambdaQueryWrapper<?>) w).getParamNameValuePairs().values().stream()
                    .anyMatch(v -> v != null && v.toString().startsWith("COMP"));
            return compQuery ? List.of() : List.of(groupPayment(new BigDecimal("200.00"), "SUCCESS", 100));
        });

        BigDecimal remaining = refundService.compensableRemaining(2L);

        assertEquals(new BigDecimal("60.00"), remaining,
                "合单子单剩余可赔额度只能扣本子单已退的 40，不能扣整组共享的 100");
    }

    @Test
    void duplicatePaymentIsRefundedWhenAnotherSuccessExists() {
        Payment second = groupPayment(new BigDecimal("100.00"), "PENDING", 0);
        second.setPayNo("P2");
        second.setGroupNo(null);
        second.setOrderId(2L);
        second.setChannel("MOCK");
        when(paymentMapper.selectOne(any())).thenReturn(second);
        when(paymentMapper.selectList(any())).thenReturn(List.of(groupPayment(new BigDecimal("100.00"), "SUCCESS", 0)));
        when(paymentMapper.update(any(), any())).thenReturn(1);
        when(userMapper.selectList(any())).thenReturn(List.of());

        boolean refunded = refundService.refundDuplicatePayment("P2", "重复支付");

        assertTrue(refunded);
        ArgumentCaptor<LambdaUpdateWrapper<Payment>> captor = paymentCaptor();
        verify(paymentMapper, org.mockito.Mockito.times(2)).update(any(), captor.capture());
        assertTrue(captor.getAllValues().get(0).getParamNameValuePairs().containsValue("REFUNDING"));
        assertTrue(captor.getAllValues().get(1).getParamNameValuePairs().containsValue("REFUNDED"));
    }

    @Test
    void singlePaymentIsNotRefundedByDuplicateCheck() {
        Payment only = groupPayment(new BigDecimal("100.00"), "PENDING", 0);
        only.setPayNo("P1");
        only.setGroupNo(null);
        only.setOrderId(2L);
        when(paymentMapper.selectOne(any())).thenReturn(only);
        when(paymentMapper.selectList(any())).thenReturn(List.of());

        boolean refunded = refundService.refundDuplicatePayment("P1", "重复支付");

        assertTrue(!refunded, "不存在其它成功支付单时绝不能误退");
        verify(paymentMapper, never()).update(any(), any());
    }

    // ---------- helpers ----------

    private void stubPaymentByGroupOnly(Payment groupPayment) {
        when(paymentMapper.selectOne(any())).thenAnswer(inv -> {
            Wrapper<?> w = inv.getArgument(0);
            String sql = w instanceof LambdaQueryWrapper ? w.getSqlSegment() : "";
            return sql.contains("group_no") ? groupPayment : null;
        });
        when(paymentMapper.update(any(), any())).thenReturn(1);
    }

    private void stubNonPaymentSideEffects() {
        when(orderMapper.update(any(), any())).thenReturn(1);
        when(orderItemMapper.selectList(any())).thenReturn(List.of());
        when(orderRefundMapper.update(any(), any())).thenReturn(1);
        when(invoiceMapper.update(any(), any())).thenReturn(0);
        when(alipayGatewayService.enabled()).thenReturn(false);
    }

    @SuppressWarnings("unchecked")
    private LambdaUpdateWrapper<Payment> captureFirstPaymentUpdate() {
        ArgumentCaptor<LambdaUpdateWrapper<Payment>> captor = paymentCaptor();
        verify(paymentMapper, org.mockito.Mockito.atLeastOnce()).update(any(), captor.capture());
        return captor.getAllValues().get(0);
    }

    @SuppressWarnings("unchecked")
    private ArgumentCaptor<LambdaUpdateWrapper<Payment>> paymentCaptor() {
        return (ArgumentCaptor<LambdaUpdateWrapper<Payment>>) (ArgumentCaptor<?>)
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
    }

    private void invokePrivate(String name, Class<?>[] types, Object... args) throws Exception {
        Method m = RefundService.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        try {
            m.invoke(refundService, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw e;
        }
    }

    private Order groupChild(Long id, String orderNo, BigDecimal payAmount) {
        Order o = new Order();
        o.setId(id);
        o.setOrderNo(orderNo);
        o.setGroupNo("G1");
        o.setUserId(7L);
        o.setMerchantId(id);
        o.setStatus("PAID");
        o.setPayAmount(payAmount);
        o.setRefundStatus("APPROVED");
        o.setRefundReason("测试退款");
        o.setCreatedAt(LocalDateTime.now());
        return o;
    }

    private Payment groupPayment(BigDecimal amount, String status, int refunded) {
        Payment p = new Payment();
        p.setId(200L);
        p.setPayNo("G1");
        p.setGroupNo("G1");
        p.setOrderId(1L);
        p.setUserId(7L);
        p.setAmount(amount);
        p.setStatus(status);
        p.setChannel("MOCK");
        p.setRefundAmount(BigDecimal.valueOf(refunded));
        return p;
    }
}
