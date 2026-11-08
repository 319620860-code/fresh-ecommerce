package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.BizException;
import com.fresh.dto.PaymentVO;
import com.fresh.entity.Order;
import com.fresh.entity.OrderGroup;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Payment;
import com.fresh.entity.Product;
import com.fresh.entity.SalesDaily;
import com.fresh.mapper.OrderGroupMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.service.AlipayGatewayService;
import com.fresh.service.ColdChainService;
import com.fresh.service.GreenService;
import com.fresh.service.NotificationService;
import com.fresh.service.OrderService;
import com.fresh.service.impl.RefundService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * H2：支付确认与订单状态原子绑定。
 *
 * <p>旧实现先抢支付单再调用 markPaid，且 markPaid 失败静默 return，
 * 于是「超时取消」与「支付回调/回查」并发时会留下「钱收了、单取消了、库存回了」的永久不一致。
 * 这里覆盖三种交错：取消抢占后支付回调、重复回调、历史遗留的支付成功+订单取消。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PaymentConfirmProcessorTest {

    @Mock private PaymentMapper paymentMapper;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderGroupMapper orderGroupMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private ProductMapper productMapper;
    @Mock private SalesDailyMapper salesDailyMapper;
    @Mock private OrderService orderService;
    @Mock private ColdChainService coldChainService;
    @Mock private NotificationService notificationService;
    @Mock private GreenService greenService;
    @Mock private AlipayGatewayService alipayGatewayService;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private RefundService refundService;

    @InjectMocks private PaymentConfirmProcessor processor;

    @BeforeEach
    void setUp() {
        initTable(Payment.class);
        initTable(Order.class);
        initTable(OrderItem.class);
        initTable(OrderGroup.class);
        initTable(Product.class);
        initTable(SalesDaily.class);
    }

    private void initTable(Class<?> entity) {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), entity);
    }

    @Test
    @DisplayName("取消×支付并发（RR 快照）：首读 CREATED，当前读为 CANCELLED → 补偿退款并抛业务异常")
    void cancelWinsThenPaymentCallbackRefunds() {
        Payment pay = payment("P1", "PENDING");
        Order created = order("CREATED");
        Order cancelled = order("CANCELLED");
        when(paymentMapper.selectOne(any())).thenReturn(pay);
        // 首次一致性读可能仍是快照里的 CREATED；markPaid 失败后必须用 FOR UPDATE 当前读拿到 CANCELLED
        when(orderMapper.selectById(1L)).thenReturn(created);
        when(orderMapper.selectOne(any())).thenReturn(cancelled);
        when(orderItemMapper.selectList(any())).thenReturn(List.of());
        when(orderService.markPaid(1L)).thenReturn(false);

        BizException ex = assertThrows(BizException.class,
                () -> processor.processConfirmation(9L, "P1"));

        assertEquals("订单已关闭，支付款将原路退回", ex.getMessage());
        verify(orderService).refundClosedOrder("F20261101000001", "P1", "支付确认时订单已关闭");
        // 订单 CAS 没抢到，支付单不能被置 SUCCESS（否则就是钱收了、单没了）
        verify(paymentMapper, never()).update(any(), any());
        verify(productMapper, never()).update(any(), any());
        verify(salesDailyMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("重复支付回调：订单已支付 → 只补写支付单，幂等返回且绝不退款")
    void duplicateCallbackDoesNotRefund() {
        Payment pay = payment("P1", "PENDING");
        Order created = order("CREATED");
        Order paid = order("PAID");
        when(paymentMapper.selectOne(any())).thenReturn(pay);
        when(orderMapper.selectById(1L)).thenReturn(created);
        when(orderMapper.selectOne(any())).thenReturn(paid);
        when(orderItemMapper.selectList(any())).thenReturn(List.of());
        when(orderService.markPaid(1L)).thenReturn(false);
        when(paymentMapper.update(any(), any())).thenReturn(1);

        PaymentVO vo = processor.processConfirmation(9L, "P1");

        assertEquals("SUCCESS", vo.getStatus());
        verify(orderService, never()).refundClosedOrder(any(), any(), any());
        verify(productMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("P1-2 同订单第二张 PENDING 被支付：不得补记 SUCCESS，自动退款并抛业务异常")
    void secondPendingPaymentIsRefundedNotRepaired() {
        Payment pay = payment("P2", "PENDING");
        when(paymentMapper.selectOne(any())).thenReturn(pay);
        when(orderMapper.selectById(1L)).thenReturn(order("CREATED"));
        when(orderMapper.selectOne(any())).thenReturn(order("PAID"));
        when(orderItemMapper.selectList(any())).thenReturn(List.of());
        when(orderService.markPaid(1L)).thenReturn(false);
        // 同订单已存在另一笔成功支付 → 本笔属于重复扣款
        when(paymentMapper.selectList(any())).thenReturn(List.of(payment("P1", "SUCCESS")));

        BizException ex = assertThrows(BizException.class,
                () -> processor.processConfirmation(9L, "P2"));

        assertEquals("检测到重复支付，本笔支付款将原路退回", ex.getMessage());
        verify(paymentMapper, never()).update(any(), any());
        verify(refundService).refundDuplicatePayment(eq("P2"), anyString());
    }

    @Test
    @DisplayName("P1-2 同订单没有其它成功支付：单笔支付仍按原逻辑补记 SUCCESS，不误退")
    void singlePendingPaymentStillRepairsWithoutRefund() {
        Payment pay = payment("P1", "PENDING");
        when(paymentMapper.selectOne(any())).thenReturn(pay);
        when(orderMapper.selectById(1L)).thenReturn(order("CREATED"));
        when(orderMapper.selectOne(any())).thenReturn(order("PAID"));
        when(orderItemMapper.selectList(any())).thenReturn(List.of());
        when(orderService.markPaid(1L)).thenReturn(false);
        when(paymentMapper.selectList(any())).thenReturn(List.of());
        when(paymentMapper.update(any(), any())).thenReturn(1);

        processor.processConfirmation(9L, "P1");

        verify(refundService, never()).refundDuplicatePayment(anyString(), anyString());
        verify(paymentMapper).update(any(), any());
    }

    @Test
    @DisplayName("支付单已被取消置 FAILED，但渠道确认已收款：原路退款并告警，不得直接报状态异常")
    void failedPaymentButChannelPaidCompensates() {
        Payment pay = payment("P1", "FAILED");
        pay.setChannel("ALIPAY");
        Order cancelled = order("CANCELLED");
        when(paymentMapper.selectOne(any())).thenReturn(pay);
        when(orderMapper.selectById(1L)).thenReturn(cancelled);
        when(alipayGatewayService.query("P1")).thenReturn(new AlipayGatewayService.QueryResult(
                "TRADE_SUCCESS", "T1", new BigDecimal("20.00"), null, null));

        BizException ex = assertThrows(BizException.class,
                () -> processor.processConfirmation(9L, "P1"));

        assertEquals("订单已关闭，支付款将原路退回", ex.getMessage());
        verify(orderService).refundClosedOrder("F20261101000001", "P1", "支付确认时订单已关闭");
        verify(paymentMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("支付单 FAILED 且渠道确认未收款：按状态异常抛出，不得误退款")
    void failedPaymentChannelNotPaidThrows() {
        Payment pay = payment("P1", "FAILED");
        pay.setChannel("ALIPAY");
        when(paymentMapper.selectOne(any())).thenReturn(pay);
        when(orderMapper.selectById(1L)).thenReturn(order("CREATED"));
        when(alipayGatewayService.query("P1")).thenReturn(new AlipayGatewayService.QueryResult(
                null, null, null, "ACQ.TRADE_NOT_EXIST", "交易不存在"));

        BizException ex = assertThrows(BizException.class,
                () -> processor.processConfirmation(9L, "P1"));

        assertEquals("支付单状态异常", ex.getMessage());
        verify(orderService, never()).refundClosedOrder(any(), any(), any());
    }

    @Test
    @DisplayName("切换渠道导致旧支付单 FAILED 但实际已付、订单仍待支付：允许 FAILED→SUCCESS 正常确认")
    void failedPaymentButOrderStillCreatedIsConfirmed() {
        Payment pay = payment("P1", "FAILED");
        pay.setChannel("ALIPAY");
        when(paymentMapper.selectOne(any())).thenReturn(pay);
        when(orderMapper.selectById(1L)).thenReturn(order("CREATED"));
        when(orderItemMapper.selectList(any())).thenReturn(List.of());
        when(alipayGatewayService.query("P1")).thenReturn(new AlipayGatewayService.QueryResult(
                "TRADE_SUCCESS", "T1", new BigDecimal("20.00"), null, null));
        when(orderService.markPaid(1L)).thenReturn(true);
        when(paymentMapper.update(any(), any())).thenReturn(1);

        PaymentVO vo = processor.processConfirmation(9L, "P1");

        assertEquals("SUCCESS", vo.getStatus());
        verify(paymentMapper).update(isNull(), any());
        verify(orderService, never()).refundClosedOrder(any(), any(), any());
    }

    @Test
    @DisplayName("历史遗留「支付单 SUCCESS + 订单已取消」：幂等分支必须主动原路退款")
    void alreadySuccessButCancelledOrderIsCompensated() {
        Payment pay = payment("P1", "SUCCESS");
        when(paymentMapper.selectOne(any())).thenReturn(pay);
        when(orderMapper.selectById(1L)).thenReturn(order("CANCELLED"));

        processor.processConfirmation(9L, "P1");

        verify(orderService).refundClosedOrder("F20261101000001", "P1", "支付确认时订单已关闭");
    }

    @Test
    @DisplayName("正常确认：先占订单 PAID，再置支付单成功，最后才累加销量")
    void salesAccumulateOnlyAfterOrderPaid() {
        Payment pay = payment("P1", "PENDING");
        Order created = order("CREATED");
        OrderItem item = new OrderItem();
        item.setOrderId(1L);
        item.setProductId(2L);
        item.setQuantity(2);
        item.setPrice(new BigDecimal("10.00"));
        Product product = new Product();
        product.setId(2L);
        product.setStatus(1);

        when(paymentMapper.selectOne(any())).thenReturn(pay);
        when(orderMapper.selectById(1L)).thenReturn(created);
        when(orderItemMapper.selectList(any())).thenReturn(List.of(item));
        when(productMapper.selectById(2L)).thenReturn(product);
        when(orderService.markPaid(1L)).thenReturn(true);
        when(paymentMapper.update(any(), any())).thenReturn(1);
        when(productMapper.update(any(), any())).thenReturn(1);
        when(salesDailyMapper.update(any(), any())).thenReturn(1);

        PaymentVO vo = processor.processConfirmation(9L, "P1");

        assertEquals("SUCCESS", vo.getStatus());
        InOrder inOrder = inOrder(orderService, paymentMapper, productMapper, salesDailyMapper);
        inOrder.verify(orderService).markPaid(1L);
        inOrder.verify(paymentMapper).update(isNull(), any());
        inOrder.verify(productMapper).update(isNull(), any());
        inOrder.verify(salesDailyMapper).update(isNull(), any());
    }

    @Test
    @DisplayName("跨店组支付全成功：组 CAS + 全部子单 PAID + 支付单 SUCCESS，绝不退款")
    void groupPaymentAllChildrenPaid() {
        Payment pay = groupPayment("G1", "PENDING");
        OrderGroup group = group("G1", "CREATED");
        Order a = groupOrder(1L, "F1", "CREATED");
        Order b = groupOrder(7L, "F2", "CREATED");
        when(orderGroupMapper.selectOne(any())).thenReturn(group);
        when(orderMapper.selectList(any())).thenReturn(List.of(a, b));
        when(orderGroupMapper.update(any(), any())).thenReturn(1);
        when(orderService.markPaid(1L)).thenReturn(true);
        when(orderService.markPaid(7L)).thenReturn(true);
        when(paymentMapper.update(any(), any())).thenReturn(1);
        when(orderItemMapper.selectList(any())).thenReturn(List.of());
        when(paymentMapper.selectOne(any())).thenReturn(pay);

        PaymentVO vo = processor.processConfirmation(9L, "G1");

        // 组号即 out_trade_no：返回单号必须是组号，前端才能按组展示
        assertEquals("G1", vo.getOrderNo());
        verify(orderService, times(2)).markPaid(anyLong());
        verify(orderService, never()).refundClosedOrder(any(), any(), any());
        verify(orderService, never()).systemCancel(any(), any());
    }

    @Test
    @DisplayName("组内任一子单不可支付：整组回滚 + 全额原路退款 + 取消子单 + 不置支付成功")
    void groupPartialFailureRollsBackAndRefunds() {
        Payment pay = groupPayment("G1", "PENDING");
        OrderGroup group = group("G1", "CREATED");
        Order a = groupOrder(1L, "F1", "CREATED");
        Order b = groupOrder(7L, "F2", "CREATED");
        when(orderGroupMapper.selectOne(any())).thenReturn(group);
        when(orderMapper.selectList(any())).thenReturn(List.of(a, b));
        when(orderGroupMapper.update(any(), any())).thenReturn(1);
        when(orderService.markPaid(1L)).thenReturn(true);
        when(orderService.markPaid(7L)).thenReturn(false);
        when(paymentMapper.selectOne(any())).thenReturn(pay);

        BizException ex = assertThrows(BizException.class,
                () -> processor.processConfirmation(9L, "G1"));

        assertEquals("账单内订单已变更，本次支付已全额原路退回", ex.getMessage());
        // 一分钱都不能留在平台：整组金额按组号全额原路退回
        verify(orderService).refundClosedOrder("G1", "G1", "组内订单 F2 已不可支付");
        // 两张子单都不允许停留在待支付，直接取消（回补库存/券/积分）
        verify(orderService).systemCancel("F1", "组内订单 F2 已不可支付");
        verify(orderService).systemCancel("F2", "组内订单 F2 已不可支付");
        // 支付单绝不能被置为 SUCCESS
        verify(paymentMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("组已关闭但钱已到账：全额原路退款，不入账")
    void paidButGroupClosedRefunds() {
        Payment pay = groupPayment("G1", "PENDING");
        OrderGroup group = group("G1", "CLOSED");
        when(orderGroupMapper.selectOne(any())).thenReturn(group);
        when(orderMapper.selectList(any())).thenReturn(List.of(groupOrder(1L, "F1", "CREATED")));
        when(paymentMapper.selectOne(any())).thenReturn(pay);

        BizException ex = assertThrows(BizException.class,
                () -> processor.processConfirmation(9L, "G1"));

        assertEquals("账单已关闭，支付款将原路退回", ex.getMessage());
        verify(orderService).refundClosedOrder("G1", "G1", "账单已关闭，支付款原路退回");
        verify(paymentMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("组支付重复回调：组已入账 → 幂等返回，不重复置单、不重复退款")
    void duplicateGroupCallbackIsIdempotent() {
        Payment pay = groupPayment("G1", "SUCCESS");
        OrderGroup group = group("G1", "PAID");
        Order a = groupOrder(1L, "F1", "PAID");
        Order b = groupOrder(7L, "F2", "PAID");
        when(orderGroupMapper.selectOne(any())).thenReturn(group);
        when(orderMapper.selectList(any())).thenReturn(List.of(a, b));
        when(paymentMapper.selectOne(any())).thenReturn(pay);

        PaymentVO vo = processor.processConfirmation(9L, "G1");

        assertEquals("SUCCESS", vo.getStatus());
        verify(orderService, never()).markPaid(anyLong());
        verify(orderService, never()).refundClosedOrder(any(), any(), any());
    }

    private OrderGroup group(String groupNo, String status) {
        OrderGroup g = new OrderGroup();
        g.setId(11L);
        g.setGroupNo(groupNo);
        g.setUserId(9L);
        g.setStatus(status);
        g.setPayAmount(new BigDecimal("50.00"));
        return g;
    }

    private Payment groupPayment(String groupNo, String status) {
        Payment p = payment(groupNo, status);
        p.setGroupNo(groupNo);
        return p;
    }

    private Order groupOrder(Long id, String orderNo, String status) {
        Order o = order(status);
        o.setId(id);
        o.setOrderNo(orderNo);
        o.setGroupNo("G1");
        return o;
    }

    private Order order(String status) {
        Order o = new Order();
        o.setId(1L);
        o.setOrderNo("F20261101000001");
        o.setUserId(9L);
        o.setMerchantId(100L);
        o.setStatus(status);
        return o;
    }

    private Payment payment(String payNo, String status) {
        Payment p = new Payment();
        p.setPayNo(payNo);
        p.setOrderId(1L);
        p.setChannel("MOCK");
        p.setStatus(status);
        p.setAmount(new BigDecimal("20.00"));
        return p;
    }
}
