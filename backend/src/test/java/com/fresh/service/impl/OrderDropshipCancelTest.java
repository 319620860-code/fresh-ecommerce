package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Payment;
import com.fresh.entity.Product;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.AlipayGatewayService;
import com.fresh.service.BatchStockService;
import com.fresh.service.CouponService;
import com.fresh.service.MemberService;
import com.fresh.service.OrderStateMachine;
import com.fresh.service.ParticipationCleaner;
import com.fresh.service.RiderCapacityService;
import com.fresh.service.StockLogService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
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
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 漏洞①：DROPSHIP（产地直发）商品下单不占库存，取消/退款也不能回补库存。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderDropshipCancelTest {

    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private PaymentMapper paymentMapper;
    @Mock private ProductMapper productMapper;
    @Mock private CouponService couponService;
    @Mock private MemberService memberService;
    @Mock private ParticipationCleaner participationCleaner;
    @Mock private RiderCapacityService riderCapacityService;
    @Mock private StockLogService stockLogService;
    @Mock private BatchStockService batchStockService;
    @Mock private AlipayGatewayService alipayGatewayService;

    @InjectMocks private OrderServiceImpl orderService;

    @BeforeEach
    void setUp() throws Exception {
        initTable(Order.class);
        initTable(OrderItem.class);
        initTable(Payment.class);
        initTable(Product.class);

        OrderStateMachine stateMachine = new OrderStateMachine(orderMapper,
                org.mockito.Mockito.mock(com.fresh.mapper.OrderGroupMapper.class));
        java.lang.reflect.Field f = OrderServiceImpl.class.getDeclaredField("orderStateMachine");
        f.setAccessible(true);
        f.set(orderService, stateMachine);

        RefundService refundService = new RefundService();
        java.lang.reflect.Field rf = OrderServiceImpl.class.getDeclaredField("refundService");
        rf.setAccessible(true);
        rf.set(orderService, refundService);
        injectRefund("orderItemMapper", orderItemMapper);
        injectRefund("productMapper", productMapper);
        injectRefund("stockLogService", stockLogService);
        injectRefund("batchStockService", batchStockService);
    }

    private void injectRefund(String name, Object value) throws Exception {
        java.lang.reflect.Field f = RefundService.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(refundServiceInstance(), value);
    }

    private RefundService refundServiceInstance() throws Exception {
        java.lang.reflect.Field rf = OrderServiceImpl.class.getDeclaredField("refundService");
        rf.setAccessible(true);
        return (RefundService) rf.get(orderService);
    }

    private void initTable(Class<?> entity) {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), entity);
    }

    @Test
    @DisplayName("直发商品订单取消：不回补商品库存、不写库存日志、不补批次，其余资源照常释放")
    void cancelDropshipOrderDoesNotRestoreStock() {
        Order order = new Order();
        order.setId(1L);
        order.setOrderNo("F20261101000001");
        order.setUserId(9L);
        order.setMerchantId(100L);
        order.setStatus("CREATED");
        order.setPointsUsed(20);

        OrderItem item = new OrderItem();
        item.setId(11L);
        item.setOrderId(1L);
        item.setProductId(2L);
        item.setQuantity(1);
        item.setPrice(new BigDecimal("10.00"));

        Product dropship = new Product();
        dropship.setId(2L);
        dropship.setFulfillmentMode("DROPSHIP");
        dropship.setStock(0);

        when(orderMapper.selectOne(any())).thenReturn(order);
        when(orderMapper.update(any(), any())).thenReturn(1);
        when(paymentMapper.selectOne(any())).thenReturn(null);
        when(orderItemMapper.selectList(any())).thenReturn(List.of(item));
        when(productMapper.selectBatchIds(any())).thenReturn(List.of(dropship));
        when(alipayGatewayService.enabled()).thenReturn(false);

        orderService.systemCancel("F20261101000001", "系统取消");

        verify(orderMapper).update(any(), any());
        verify(productMapper, never()).update(any(), any());
        verifyNoInteractions(stockLogService);
        verifyNoInteractions(batchStockService);
        // 其余资源仍要归还
        verify(couponService).releaseByOrderNo("F20261101000001");
        verify(memberService).refundPoints(9L, 20, "F20261101000001");
        verify(participationCleaner).releaseByOrderId(1L);
    }
}
