package com.fresh.service.impl;

import com.fresh.common.SimpleCache;
import com.fresh.dto.ProductDetailVO;
import com.fresh.entity.Category;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * D7 缓存扩面单测：商品详情 60s 进程内缓存 ——
 * 首次装载 / 二次命中不再打库 / 失效后重新装载。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProductDetailCacheTest {

    @Mock private ProductMapper productMapper;
    @Mock private CategoryMapper categoryMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private DiscountReminderMapper discountReminderMapper;

    private ProductServiceImpl service;
    private SimpleCache cache;

    @BeforeEach
    void setUp() {
        service = new ProductServiceImpl();
        cache = new SimpleCache();
        inject(service, "productMapper", productMapper);
        inject(service, "categoryMapper", categoryMapper);
        inject(service, "merchantMapper", merchantMapper);
        inject(service, "discountReminderMapper", discountReminderMapper);
        inject(service, "cache", cache);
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

    private Product onShelf() {
        Product p = new Product();
        p.setId(10L);
        p.setName("冰鲜三文鱼");
        p.setStatus(1);
        p.setStock(100);
        p.setSales(50);
        p.setCategoryId(1L);
        p.setMerchantId(2L);
        return p;
    }

    /** 首次调用装载并写缓存；第二次命中缓存，productMapper 只查一次。 */
    @Test
    void secondCallHitsCacheWithoutDbQuery() {
        Product p = onShelf();
        when(productMapper.selectById(10L)).thenReturn(p);
        Category c = new Category();
        c.setId(1L);
        c.setName("海鲜水产");
        when(categoryMapper.selectById(1L)).thenReturn(c);
        when(merchantMapper.selectById(2L)).thenReturn(null);
        when(discountReminderMapper.selectOne(any())).thenReturn(null);
        when(productMapper.selectList(any())).thenReturn(java.util.List.of());

        ProductDetailVO first = service.detail(10L);
        ProductDetailVO second = service.detail(10L);

        assertSame(first, second, "60s 内第二次请求应命中缓存返回同一 VO");
        verify(productMapper, times(1)).selectById(10L);
    }

    /** 商家改商品后 evict（业务层调用）：再次访问重新装载，读到新数据。 */
    @Test
    void evictForcesReload() {
        Product p = onShelf();
        when(productMapper.selectById(10L)).thenReturn(p);
        when(categoryMapper.selectById(1L)).thenReturn(null);
        when(merchantMapper.selectById(2L)).thenReturn(null);
        when(discountReminderMapper.selectOne(any())).thenReturn(null);
        when(productMapper.selectList(any())).thenReturn(java.util.List.of());

        service.detail(10L);
        // 模拟商品写操作后的主动失效（业务层调用 cache.evict("product:detail:10")）
        cache.evict("product:detail:10");
        service.detail(10L);

        verify(productMapper, times(2)).selectById(10L);
    }

    /** M3：库存不写入详情缓存，命中缓存时也实时读取，下单/取消/回补后不会显示旧库存。 */
    @Test
    void stockIsReadLiveOnCacheHit() {
        Product p = onShelf();
        when(productMapper.selectById(10L)).thenReturn(p);
        when(categoryMapper.selectById(1L)).thenReturn(null);
        when(merchantMapper.selectById(2L)).thenReturn(null);
        when(discountReminderMapper.selectOne(any())).thenReturn(null);
        when(productMapper.selectList(any())).thenReturn(java.util.List.of());
        Product live = new Product();
        live.setId(10L);
        live.setStock(7);
        when(productMapper.selectOne(any())).thenReturn(live);

        ProductDetailVO first = service.detail(10L);
        ProductDetailVO second = service.detail(10L);

        assertEquals(7, second.getStock(), "命中缓存时库存也应实时刷新");
        assertEquals(7, first.getStock());
        verify(productMapper, times(1)).selectById(10L);
    }
}
