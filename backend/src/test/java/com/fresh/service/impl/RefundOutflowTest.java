package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.dto.OperatingMetricsVO;
import com.fresh.entity.Order;
import com.fresh.entity.Payment;
import com.fresh.entity.ProductBatch;
import com.fresh.entity.StockLog;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.ProductBatchMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.StockLogMapper;
import com.fresh.service.OperatingMetricsService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 全站出金口径：outflowOf = 退款 + 赔付（COMP 独立支付单），排除 DUP 冲销。
 * 净销售额 = 实付 − outflowOf，杜绝「先赔付、后整单退款」被扣两遍。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RefundOutflowTest {

    @Mock private OrderMapper orderMapper;
    @Mock private PaymentMapper paymentMapper;
    @Mock private ProductMapper productMapper;
    @Mock private ProductBatchMapper batchMapper;
    @Mock private StockLogMapper stockLogMapper;

    private RefundService refundService;

    @BeforeEach
    void setUp() throws Exception {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Payment.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), StockLog.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ProductBatch.class);
        refundService = new RefundService();
        injectRefund("orderMapper", orderMapper);
        injectRefund("paymentMapper", paymentMapper);
    }

    private void injectRefund(String name, Object value) throws Exception {
        Field f = RefundService.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(refundService, value);
    }

    private Order order(String payAmount) {
        Order o = new Order();
        o.setId(1L);
        o.setOrderNo("F20261110000001");
        o.setGroupNo("F20261110000001");
        o.setPayAmount(new BigDecimal(payAmount));
        o.setRefundStatus("NONE");
        return o;
    }

    private Payment payment(String payNo, String refundAmount, String refundNo) {
        Payment p = new Payment();
        p.setOrderId(1L);
        p.setPayNo(payNo);
        p.setRefundNo(refundNo);
        p.setStatus("REFUNDED");
        p.setRefundAmount(new BigDecimal(refundAmount));
        return p;
    }

    @Test
    @DisplayName("整单退款叠加赔付：出金等于实付，净额归零且不重复扣")
    void fullRefundPlusCompensationDoesNotDoubleCount() {
        Order o = order("100.00");
        o.setRefundStatus("REFUNDED");
        o.setRefundAmount(new BigDecimal("80.00"));
        when(orderMapper.selectById(1L)).thenReturn(o);
        when(paymentMapper.selectList(any())).thenReturn(List.of(
                payment("PAY20261110000001", "80.00", "RF20261111000001"),
                payment("COMP20261111000001", "20.00", "RF20261111000002")));

        BigDecimal outflow = refundService.outflowOf(1L);
        assertEquals(0, new BigDecimal("100.00").compareTo(outflow));
        // 净额 = 实付 − 出金 = 0，赔付没有被二次扣减
        assertEquals(0, BigDecimal.ZERO.compareTo(o.getPayAmount().subtract(outflow)));
        assertEquals(0, BigDecimal.ZERO.compareTo(refundService.compensableRemaining(1L)));
    }

    @Test
    @DisplayName("REFUNDING 状态的赔付也计入已出金（网关未确认但金额已承诺）")
    void refundingCompensationCounts() {
        when(orderMapper.selectById(1L)).thenReturn(order("100.00"));
        Payment comp = payment("COMP2026111100001", "20.00", "RF20261111000002");
        comp.setStatus("REFUNDING");
        when(paymentMapper.selectList(any())).thenReturn(List.of(comp));

        assertEquals(0, new BigDecimal("20.00").compareTo(refundService.outflowOf(1L)));
    }

    @Test
    @DisplayName("DUP 开头的重复支付冲销不计入本单出金")
    void duplicateRefundExcluded() {
        when(orderMapper.selectById(1L)).thenReturn(order("100.00"));
        when(paymentMapper.selectList(any())).thenReturn(List.of(
                payment("PAY20261110000001", "100.00", "DUP20261111000001")));

        assertEquals(0, BigDecimal.ZERO.compareTo(refundService.outflowOf(1L)));
        assertEquals(0, new BigDecimal("100.00").compareTo(refundService.compensableRemaining(1L)));
    }

    @Test
    @DisplayName("合单子单：部分退款 + 整单退款 + 本单赔付，不串入组内其它子单")
    void groupChildUsesOwnLedger() {
        Order o = order("100.00");
        o.setGroupNo("G20261110000001");
        o.setOrderNo("F20261110000002");
        o.setRefundStatus("REFUNDED");
        o.setRefundAmount(new BigDecimal("50.00"));
        o.setPartialRefundAmount(new BigDecimal("30.00"));
        when(orderMapper.selectById(1L)).thenReturn(o);
        when(paymentMapper.selectList(any())).thenReturn(List.of(
                payment("COMP2026111100001", "20.00", "RF20261111000002")));

        assertEquals(0, new BigDecimal("100.00").compareTo(refundService.outflowOf(1L)));
    }

    @Test
    @DisplayName("跨日赔付归属支付日：11-11 的赔付计入 11-10 支付订单的净额")
    void crossDayCompensationAttributedToPayDay() throws Exception {
        Order paid = order("100.00");
        paid.setStatus("COMPLETED");
        paid.setPayTime(LocalDateTime.of(2026, 11, 10, 10, 0));
        Payment comp = payment("COMP2026111100001", "20.00", "RF20261111000002");
        comp.setRefundTime(LocalDateTime.of(2026, 11, 11, 9, 0));

        when(orderMapper.selectList(any())).thenReturn(List.of(paid));
        when(paymentMapper.selectList(any())).thenReturn(List.of(comp));
        when(productMapper.selectList(any())).thenReturn(List.of());
        when(batchMapper.selectList(any())).thenReturn(List.of());
        when(stockLogMapper.selectList(any())).thenReturn(List.of());

        OperatingMetricsService metrics = new OperatingMetricsService();
        injectMetrics(metrics, "orderMapper", orderMapper);
        injectMetrics(metrics, "refundService", refundService);
        injectMetrics(metrics, "productMapper", productMapper);
        injectMetrics(metrics, "batchMapper", batchMapper);
        injectMetrics(metrics, "stockLogMapper", stockLogMapper);

        OperatingMetricsVO payDay = metrics.compute(null, LocalDate.of(2026, 11, 10), 30);
        assertNotNull(payDay.getTodayNetSales());
        assertEquals(0, new BigDecimal("80.00").compareTo(payDay.getTodayNetSales()));
        assertEquals(1L, payDay.getTodayPaidOrders());

        // 赔付发生日不是支付日，该日没有新增支付订单，不重复计一笔
        OperatingMetricsVO compDay = metrics.compute(null, LocalDate.of(2026, 11, 11), 30);
        assertEquals(0, BigDecimal.ZERO.compareTo(compDay.getTodayNetSales()));
        assertEquals(0L, compDay.getTodayPaidOrders());
    }

    private void injectMetrics(OperatingMetricsService target, String name, Object value) throws Exception {
        Field f = OperatingMetricsService.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
