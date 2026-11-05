package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.CartItem;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.Product;
import com.fresh.mapper.CartItemMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.ProductMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 并发首次加购：两个请求都判「购物车无此商品」，后到者撞 uk_user_product 唯一键。
 * 期望：捕获重复键后走原子累加，最终数量等于各次加购之和，且不向调用方抛异常。
 */
class CartConcurrentAddTest {

    private static final int STOCK = 1000;
    private static final int QTY = 2;

    private CartServiceImpl service;
    private final Object lock = new Object();
    private final AtomicInteger storedQty = new AtomicInteger(0);
    private final List<String> updateSql = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void setUp() {
        // 纯单测不经 Spring 启动：Lambda 条件列名依赖 TableInfo 缓存，需手动初始化
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CartItem.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), PresaleActivity.class);

        CartItemMapper cartItemMapper = mock(CartItemMapper.class);
        ProductMapper productMapper = mock(ProductMapper.class);
        PresaleActivityMapper presaleActivityMapper = mock(PresaleActivityMapper.class);

        Product product = new Product();
        product.setId(10L);
        product.setName("普罗旺斯番茄");
        product.setStatus(1);
        product.setStock(STOCK);
        when(productMapper.selectById(10L)).thenReturn(product);
        when(presaleActivityMapper.selectCount(any())).thenReturn(0L);

        // 模拟并发窗口：所有线程都在写入前读到「不存在」
        when(cartItemMapper.selectOne(any())).thenReturn(null);

        AtomicInteger insertCalls = new AtomicInteger();
        when(cartItemMapper.insert(any(CartItem.class))).thenAnswer(inv -> {
            synchronized (lock) {
                if (insertCalls.incrementAndGet() == 1) {
                    CartItem item = inv.getArgument(0);
                    storedQty.set(item.getQuantity());
                    return 1;
                }
            }
            throw new DuplicateKeyException("Duplicate entry for key 'uk_user_product'");
        });

        when(cartItemMapper.update(any(), any())).thenAnswer(inv -> {
            Wrapper<CartItem> wrapper = inv.getArgument(1);
            synchronized (lock) {
                updateSql.add(String.valueOf(wrapper.getSqlSet()));
                storedQty.set(Math.min(storedQty.get() + QTY, STOCK));
                return 1;
            }
        });

        service = new CartServiceImpl();
        ReflectionTestUtils.setField(service, "cartItemMapper", cartItemMapper);
        ReflectionTestUtils.setField(service, "productMapper", productMapper);
        ReflectionTestUtils.setField(service, "presaleActivityMapper", presaleActivityMapper);
        ReflectionTestUtils.setField(service, "discountReminderMapper", mock(DiscountReminderMapper.class));
        ReflectionTestUtils.setField(service, "merchantMapper", mock(MerchantMapper.class));
    }

    @Test
    void concurrentFirstAddNeverThrowsAndSumsUp() throws Exception {
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();

        for (int i = 0; i < threads; i++) {
            new Thread(() -> {
                try {
                    start.await();
                    service.add(1L, 10L, QTY);
                } catch (Throwable t) {
                    errors.add(t);
                } finally {
                    done.countDown();
                }
            }).start();
        }
        start.countDown();
        done.await();

        assertTrue(errors.isEmpty(), "并发加购不应抛异常，实际：" + errors);
        assertEquals(threads * QTY, storedQty.get(), "最终数量应等于各次加购之和");
        // 除首次插入外的请求全部走原子累加，且累加表达式带库存封顶
        assertEquals(threads - 1, updateSql.size());
        assertTrue(updateSql.stream().allMatch(sql -> sql.contains("LEAST(quantity + " + QTY) && sql.contains(String.valueOf(STOCK))),
                "应使用 SQL 原子累加，而不是读-改-写：" + updateSql);
    }
}
