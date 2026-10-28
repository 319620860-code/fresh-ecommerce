package com.fresh.service.impl;

import com.fresh.dto.CartCrossSellVO;
import com.fresh.entity.CartItem;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.mapper.CartItemMapper;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * P1-5 购物车搭配购：订单共现打分、下架/售罄过滤、类目热销兜底、空车退化。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProductServiceImplCartCrossSellTest {

    @Mock private ProductMapper productMapper;
    @Mock private CartItemMapper cartItemMapper;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private DiscountReminderMapper discountReminderMapper;
    @Mock private CategoryMapper categoryMapper;
    @Mock private MerchantMapper merchantMapper;

    private ProductServiceImpl service;
    private final List<Product> allProducts = new ArrayList<>();

    @BeforeEach
    void setUp() {
        registerTableInfo(CartItem.class);
        registerTableInfo(Order.class);
        registerTableInfo(OrderItem.class);
        registerTableInfo(Product.class);
        registerTableInfo(DiscountReminder.class);

        service = new ProductServiceImpl();
        inject(service, "productMapper", productMapper);
        inject(service, "cartItemMapper", cartItemMapper);
        inject(service, "orderMapper", orderMapper);
        inject(service, "orderItemMapper", orderItemMapper);
        inject(service, "discountReminderMapper", discountReminderMapper);
        inject(service, "categoryMapper", categoryMapper);
        inject(service, "merchantMapper", merchantMapper);

        when(productMapper.selectBatchIds(any())).thenAnswer(inv -> {
            Collection<?> ids = inv.getArgument(0);
            return allProducts.stream().filter(p -> ids.contains(p.getId())).toList();
        });
        when(productMapper.selectList(any())).thenAnswer(inv -> allProducts.stream()
                .filter(p -> Integer.valueOf(1).equals(p.getStatus())
                        && p.getStock() != null && p.getStock() > 0)
                .toList());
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

    private Product product(long id, String name, long categoryId, int status, int stock, int sales) {
        Product p = new Product();
        p.setId(id);
        p.setName(name);
        p.setCategoryId(categoryId);
        p.setMerchantId(2L);
        p.setStatus(status);
        p.setStock(stock);
        p.setSales(sales);
        p.setPrice(new BigDecimal("9.90"));
        allProducts.add(p);
        return p;
    }

    private void cart(long productId) {
        CartItem c = new CartItem();
        c.setId(productId);
        c.setUserId(1L);
        c.setProductId(productId);
        c.setQuantity(1);
        when(cartItemMapper.selectList(any())).thenReturn(List.of(c));
    }

    private void paidOrders(List<long[]> baskets, String status) {
        List<Order> orders = new ArrayList<>();
        List<OrderItem> items = new ArrayList<>();
        long orderId = 900L;
        for (long[] basket : baskets) {
            Order o = new Order();
            o.setId(orderId);
            o.setOrderNo("O" + orderId);
            o.setUserId(8L);
            o.setStatus(status);
            orders.add(o);
            for (long pid : basket) {
                OrderItem it = new OrderItem();
                it.setId(orderId * 10 + pid);
                it.setOrderId(orderId);
                it.setProductId(pid);
                items.add(it);
            }
            orderId++;
        }
        when(orderMapper.selectList(any())).thenReturn(orders);
        when(orderItemMapper.selectList(any())).thenReturn(items);
    }

    /** 共现优先：命中购物车的订单越多，排位越前；推荐理由带上购物车商品名。 */
    @Test
    void recommendsCoPurchaseFirstWithReason() {
        product(1L, "基围虾", 10L, 1, 50, 10);
        product(2L, "柠檬", 10L, 1, 50, 100);
        product(3L, "精酿啤酒", 20L, 1, 50, 200);
        cart(1L);
        paidOrders(List.of(new long[]{1, 2}, new long[]{1, 2, 3}), "PAID");

        CartCrossSellVO vo = service.cartCrossSell(1L, 2);

        assertEquals(2, vo.getItems().size());
        assertEquals(2L, vo.getItems().get(0).getId());
        assertEquals(3L, vo.getItems().get(1).getId());
        assertEquals("CO_PURCHASE", vo.getItems().get(0).getStrategy());
        assertEquals(2, vo.getItems().get(0).getCoCount());
        assertEquals(1, vo.getItems().get(1).getCoCount());
        assertTrue(vo.getItems().get(0).getReason().contains("基围虾"));
        assertFalse(vo.getCartEmpty());
        assertTrue(vo.getSummary().contains("基围虾"));
        assertEquals(1, vo.getBasedOn().size());
    }

    /** 共现不足按类目热销补位：同分类优先于全站更高销量。 */
    @Test
    void fallsBackToCategoryHotThenGlobalHot() {
        product(1L, "基围虾", 10L, 1, 50, 10);
        product(2L, "柠檬", 10L, 1, 50, 50);
        product(3L, "进口牛排", 30L, 1, 50, 5000);
        cart(1L);
        paidOrders(List.of(), "PAID");

        CartCrossSellVO vo = service.cartCrossSell(1L, 2);

        assertEquals(2L, vo.getItems().get(0).getId(), "同分类热销应先于全站更高销量");
        assertEquals("同类热销", vo.getItems().get(0).getReason());
        assertEquals("HOT_FALLBACK", vo.getItems().get(0).getStrategy());
        assertEquals(3L, vo.getItems().get(1).getId());
        assertEquals("大家都在买", vo.getItems().get(1).getReason());
        assertEquals(0, vo.getItems().get(1).getCoCount());
    }

    /** 空车退化：全站热销 + cartEmpty 标记。 */
    @Test
    void emptyCartDegradesToGlobalHot() {
        product(1L, "基围虾", 10L, 1, 50, 100);
        product(2L, "进口牛排", 30L, 1, 50, 5000);
        when(cartItemMapper.selectList(any())).thenReturn(List.of());
        paidOrders(List.of(), "PAID");

        CartCrossSellVO vo = service.cartCrossSell(1L, 2);

        assertEquals(2, vo.getItems().size());
        assertEquals(2L, vo.getItems().get(0).getId());
        assertTrue(vo.getCartEmpty());
        assertEquals("大家都在买", vo.getSummary());
        assertTrue(vo.getBasedOn().isEmpty());
    }

    /** 下架 / 售罄的共现商品不得进入推荐，由兜底补位。 */
    @Test
    void excludesOffShelfAndSoldOutCandidates() {
        product(1L, "基围虾", 10L, 1, 50, 10);
        product(2L, "已下架商品", 10L, 0, 50, 100);
        product(3L, "售罄商品", 10L, 1, 0, 100);
        product(4L, "鸡蛋", 10L, 1, 50, 30);
        cart(1L);
        paidOrders(List.of(new long[]{1, 2, 3}), "PAID");

        CartCrossSellVO vo = service.cartCrossSell(1L, 2);

        assertTrue(vo.getItems().stream().noneMatch(i -> i.getId() == 2L || i.getId() == 3L));
        assertEquals(4L, vo.getItems().get(0).getId());
        assertEquals("HOT_FALLBACK", vo.getItems().get(0).getStrategy());
    }
}
