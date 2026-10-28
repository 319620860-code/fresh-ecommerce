package com.fresh.config;

import com.fresh.entity.Address;
import com.fresh.entity.LogisticsTrace;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Payment;
import com.fresh.entity.Product;
import com.fresh.entity.Review;
import com.fresh.entity.User;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.LogisticsTraceMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.ReviewMapper;
import com.fresh.mapper.UserMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 演示评价种子的引用完整性：评价只能挂在真实订单明细上（review.order_item_id 唯一，一个明细一条），
 * 早期写法自造 order_id=900001… 造出过无主行（台账 ㊱）。
 */
@ExtendWith(MockitoExtension.class)
class DemoReviewSeedTest {

    @Mock private UserMapper userMapper;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private ProductMapper productMapper;
    @Mock private AddressMapper addressMapper;
    @Mock private ReviewMapper reviewMapper;
    @Mock private PaymentMapper paymentMapper;
    @Mock private LogisticsTraceMapper logisticsTraceMapper;

    @InjectMocks private DemoDataInitializer initializer;

    private static final String ANCHOR_NO = "FDEMO0007REVK";

    private User demoUser() {
        User u = new User();
        u.setId(3L);
        u.setUsername("user");
        return u;
    }

    private Order anchorOrder() {
        Order o = new Order();
        o.setId(24L);
        o.setOrderNo(ANCHOR_NO);
        o.setUserId(3L);
        o.setStatus("COMPLETED");
        o.setReceiveTime(LocalDateTime.now().minusDays(2));
        return o;
    }

    private OrderItem item(long id, long productId, String name) {
        OrderItem it = new OrderItem();
        it.setId(id);
        it.setOrderId(24L);
        it.setProductId(productId);
        it.setProductName(name);
        it.setPrice(new BigDecimal("29.90"));
        it.setQuantity(1);
        return it;
    }

    @Test
    @DisplayName("明细已评过 → 零增长，不再插评价")
    void alreadyReviewedItemsAreNotSeededAgain() {
        when(userMapper.selectOne(any())).thenReturn(demoUser());
        when(orderMapper.selectOne(any())).thenReturn(anchorOrder());
        when(orderItemMapper.selectList(any())).thenReturn(
                List.of(item(25, 1, "山东烟台红富士苹果 5kg 礼盒装")));
        when(reviewMapper.selectCount(any())).thenReturn(1L);

        ReflectionTestUtils.invokeMethod(initializer, "initReviews");

        verify(reviewMapper, never()).insert(any(Review.class));
    }

    @Test
    @DisplayName("评价引用锚单的真实单号与明细 id，不写自造的 900001")
    void reviewAnchorsToRealOrderItem() {
        when(userMapper.selectOne(any())).thenReturn(demoUser());
        when(orderMapper.selectOne(any())).thenReturn(anchorOrder());
        when(orderItemMapper.selectList(any())).thenReturn(
                List.of(item(25, 1, "山东烟台红富士苹果 5kg 礼盒装")));
        when(reviewMapper.selectCount(any())).thenReturn(0L);

        ReflectionTestUtils.invokeMethod(initializer, "initReviews");

        ArgumentCaptor<Review> captor = ArgumentCaptor.forClass(Review.class);
        verify(reviewMapper).insert(captor.capture());
        Review saved = captor.getValue();
        assertEquals(24L, saved.getOrderId());
        assertEquals(25L, saved.getOrderItemId());
        assertEquals(1L, saved.getProductId());
        assertEquals(3L, saved.getUserId());
        assertNotNull(saved.getContent());
        // 评价时间必须晚于签收时间，否则订单详情与评价管理互相矛盾
        assertTrue(saved.getCreatedAt().isAfter(anchorOrder().getReceiveTime()));
    }

    @Test
    @DisplayName("纯 Java 冷启无锚单 → 连单带明细、支付流水、签收轨迹一起补，评价挂在新明细上")
    void coldBootSeedsWholeReviewAnchorBlock() {
        when(userMapper.selectOne(any())).thenReturn(demoUser());
        when(orderMapper.selectOne(any())).thenReturn(null);
        Address addr = new Address();
        addr.setId(9L);
        addr.setUserId(3L);
        addr.setReceiver("张三");
        addr.setPhone("13800000000");
        addr.setProvince("四川省");
        addr.setCity("成都市");
        addr.setDistrict("锦江区");
        addr.setDetail("某街 1 号");
        when(addressMapper.selectOne(any())).thenReturn(addr);
        Product p1 = new Product();
        p1.setId(1L);
        p1.setName("山东烟台红富士苹果 5kg 礼盒装");
        p1.setPrice(new BigDecimal("69.90"));
        p1.setMerchantId(1L);
        when(productMapper.selectList(any())).thenReturn(List.of(p1));
        when(logisticsTraceMapper.selectCount(any())).thenReturn(0L);
        // 锚单落库后按 orderId 回查明细：返回新建的那条，id 与前面用例一致即可
        when(orderItemMapper.selectList(any())).thenReturn(
                List.of(item(25, 1, "山东烟台红富士苹果 5kg 礼盒装")));
        when(reviewMapper.selectCount(any())).thenReturn(0L);

        ReflectionTestUtils.invokeMethod(initializer, "initReviews");

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(orderCaptor.capture());
        Order created = orderCaptor.getValue();
        assertEquals(ANCHOR_NO, created.getOrderNo());
        assertEquals("COMPLETED", created.getStatus());
        assertEquals(0, new BigDecimal("75.90").compareTo(created.getPayAmount()));
        verify(orderItemMapper).insert(any(OrderItem.class));
        verify(paymentMapper).insert(any(Payment.class));
        verify(logisticsTraceMapper, times(4)).insert(any(LogisticsTrace.class));
        ArgumentCaptor<Review> reviewCaptor = ArgumentCaptor.forClass(Review.class);
        verify(reviewMapper).insert(reviewCaptor.capture());
        assertEquals(created.getId(), reviewCaptor.getValue().getOrderId());
    }
}
