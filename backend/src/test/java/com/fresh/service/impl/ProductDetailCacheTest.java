package com.fresh.service.impl;

import com.fresh.common.BizException;
import com.fresh.common.SimpleCache;
import com.fresh.dto.ProductDetailVO;
import com.fresh.dto.ProductSpecForm;
import com.fresh.dto.ProductSpecVO;
import com.fresh.entity.Category;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.entity.ProductSpec;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.ProductSpecMapper;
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
    @Mock private ProductSpecMapper productSpecMapper;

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
        inject(service, "productSpecMapper", productSpecMapper);
        inject(service, "cache", cache);
        // 无规格商品是存量常态：默认返回空规格列表，避免每个用例重复打桩
        when(productSpecMapper.selectList(any())).thenReturn(java.util.List.of());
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
        when(productMapper.selectOne(any())).thenReturn(p);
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
        when(productMapper.selectOne(any())).thenReturn(p);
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

    /**
     * 规格价随详情实时读取（不再随详情静态缓存）：命中缓存也会查 product_spec，
     * 保证规格改价、跨实例改规格立即生效；商家改规格仍会 evict 详情静态装配。
     */
    @Test
    void specListIsCachedAndInvalidatedBySpecUpdate() {
        Product p = onShelf();
        when(productMapper.selectById(10L)).thenReturn(p);
        when(productMapper.selectOne(any())).thenReturn(p);
        when(categoryMapper.selectById(1L)).thenReturn(null);
        when(merchantMapper.selectById(2L)).thenReturn(null);
        when(discountReminderMapper.selectOne(any())).thenReturn(null);
        when(productMapper.selectList(any())).thenReturn(java.util.List.of());

        ProductSpec initial = new ProductSpec();
        initial.setId(3L);
        initial.setProductId(10L);
        initial.setSpecName("1斤尝鲜装");
        initial.setPrice(new java.math.BigDecimal("9.90"));
        initial.setStatus(1);
        initial.setSort(1);
        when(productSpecMapper.selectList(any())).thenReturn(java.util.List.of(initial));

        ProductDetailVO first = service.detail(10L);
        ProductDetailVO second = service.detail(10L);
        assertEquals(1, second.getSpecs().size(), "规格列表应随详情 VO 一起返回");
        assertEquals("1斤尝鲜装", second.getSpecs().get(0).getSpecName());
        assertSame(first, second, "详情静态装配仍命中缓存");
        verify(productSpecMapper, times(2)).selectList(any());

        // 模拟商家端规格写操作：真实调用 updateProductSpec，验证其主动失效 product:detail: 缓存
        MerchantConsoleServiceImpl merchantService = new MerchantConsoleServiceImpl();
        inject(merchantService, "merchantMapper", merchantMapper);
        inject(merchantService, "productMapper", productMapper);
        inject(merchantService, "productSpecMapper", productSpecMapper);
        inject(merchantService, "cache", cache);
        Merchant approved = new Merchant();
        approved.setId(2L);
        approved.setUserId(7L);
        approved.setAuditStatus("APPROVED");
        when(merchantMapper.selectOne(any())).thenReturn(approved);
        when(productSpecMapper.selectById(3L)).thenReturn(initial);
        when(productSpecMapper.selectCount(any())).thenReturn(0L);

        ProductSpecForm form = new ProductSpecForm();
        form.setSpecName("1斤尝鲜装");
        form.setPrice(new java.math.BigDecimal("11.90"));
        form.setStatus(1);
        form.setSort(1);
        ProductSpecVO updated = merchantService.updateProductSpec(7L, 3L, form);
        assertEquals(new java.math.BigDecimal("11.90"), updated.getPrice());

        ProductSpec changed = new ProductSpec();
        changed.setId(3L);
        changed.setProductId(10L);
        changed.setSpecName("1斤尝鲜装");
        changed.setPrice(new java.math.BigDecimal("11.90"));
        changed.setStatus(1);
        changed.setSort(1);
        when(productSpecMapper.selectList(any())).thenReturn(java.util.List.of(changed));

        ProductDetailVO reloaded = service.detail(10L);
        assertEquals(new java.math.BigDecimal("11.90"), reloaded.getSpecs().get(0).getPrice(),
                "规格改价后详情应立即读到新规格价");
        verify(productSpecMapper, times(3)).selectList(any());
    }

    /** 改价/折扣开始或结束不改缓存 key、不依赖失效：命中缓存也要返回实时生效价。 */
    @Test
    void priceAndDiscountAreReadLiveOnCacheHit() {
        Product p = onShelf();
        p.setPrice(new java.math.BigDecimal("39.90"));
        when(productMapper.selectById(10L)).thenReturn(p);
        when(productMapper.selectOne(any())).thenReturn(p);
        when(categoryMapper.selectById(1L)).thenReturn(null);
        when(merchantMapper.selectById(2L)).thenReturn(null);
        when(productMapper.selectList(any())).thenReturn(java.util.List.of());
        when(discountReminderMapper.selectOne(any())).thenReturn(null);

        assertEquals(new java.math.BigDecimal("39.90"), service.detail(10L).getPrice());

        DiscountReminder d = new DiscountReminder();
        d.setProductId(10L);
        d.setDiscountRate(new java.math.BigDecimal("0.80"));
        d.setDiscountPrice(new java.math.BigDecimal("31.92"));
        d.setStatus(1);
        when(discountReminderMapper.selectOne(any())).thenReturn(d);

        ProductDetailVO hit = service.detail(10L);
        assertEquals(new java.math.BigDecimal("31.92"), hit.getPrice(),
                "活动开始后命中缓存也必须立即返回折后价");
        assertEquals(new java.math.BigDecimal("0.80"), hit.getDiscountRate());
        verify(productMapper, times(1)).selectById(10L);
    }

    /** 不存在的商品写入墓碑：重复查询不回源（防穿透）。 */
    @Test
    void missingProductIsNegativeCached() {
        when(productMapper.selectById(99L)).thenReturn(null);

        assertThrows(BizException.class, () -> service.detail(99L));
        assertThrows(BizException.class, () -> service.detail(99L));

        verify(productMapper, times(1)).selectById(99L);
    }
}
