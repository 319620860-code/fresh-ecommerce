package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.ProductPageQuery;
import com.fresh.dto.ProductVO;
import com.fresh.entity.Product;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * M1：搜索/排序全量内存分页整改 ——
 * 关键词只走 FULLTEXT、价格排序下推 SQL、size 统一钳制到 100。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProductSearchPagingTest {

    @Mock
    private ProductMapper productMapper;
    @Mock
    private CategoryMapper categoryMapper;
    @Mock
    private MerchantMapper merchantMapper;
    @Mock
    private DiscountReminderMapper discountReminderMapper;

    private ProductServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ProductServiceImpl();
        inject("productMapper", productMapper);
        inject("categoryMapper", categoryMapper);
        inject("merchantMapper", merchantMapper);
        inject("discountReminderMapper", discountReminderMapper);
        when(productMapper.selectPage(any(), any())).thenAnswer(inv -> new Page<Product>());
    }

    private void inject(String field, Object value) {
        try {
            java.lang.reflect.Field f = ProductServiceImpl.class.getDeclaredField(field);
            f.setAccessible(true);
            f.set(service, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private ProductPageQuery query(String keyword, String sort, Long size) {
        ProductPageQuery q = new ProductPageQuery();
        q.setPage(1L);
        q.setSize(size);
        q.setKeyword(keyword);
        q.setSort(sort);
        return q;
    }

    @SuppressWarnings("unchecked")
    private QueryWrapper<Product> captureWrapper(ArgumentCaptor<Page<Product>> pageCaptor) {
        ArgumentCaptor<Wrapper<Product>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(productMapper).selectPage(pageCaptor.capture(), wrapperCaptor.capture());
        return (QueryWrapper<Product>) wrapperCaptor.getValue();
    }

    @Test
    @DisplayName("size=99999 被钳制到 100，不再返回全量")
    @SuppressWarnings("unchecked")
    void sizeCappedAt100() {
        ArgumentCaptor<Page<Product>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        service.page(query(null, null, 99999L));

        QueryWrapper<Product> wrapper = captureWrapper(pageCaptor);
        assertEquals(100, pageCaptor.getValue().getSize());
        assertTrue(wrapper.getSqlSegment().contains("sales DESC"));
    }

    @Test
    @DisplayName("关键词 ≥2 字只走 FULLTEXT，不再 LIKE 全表扫")
    @SuppressWarnings("unchecked")
    void keywordUsesFulltextOnly() {
        ArgumentCaptor<Page<Product>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        service.page(query("番茄", null, 12L));

        QueryWrapper<Product> wrapper = captureWrapper(pageCaptor);
        String sql = wrapper.getSqlSegment();
        assertTrue(sql.contains("MATCH(name, subtitle) AGAINST"), sql);
        assertFalse(sql.toUpperCase().contains("LIKE"), sql);
    }

    @Test
    @DisplayName("价格排序下推 SQL（到手价子查询），不再全量 selectList + 内存排序")
    @SuppressWarnings("unchecked")
    void priceSortUsesSql() {
        ArgumentCaptor<Page<Product>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        service.page(query(null, "price_desc", 12L));

        QueryWrapper<Product> wrapper = captureWrapper(pageCaptor);
        String sql = wrapper.getSqlSegment();
        assertTrue(sql.contains("discount_price"), sql);
        assertTrue(sql.contains("ORDER BY"), sql);
        verify(productMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("无关键词保持原有销量倒序路径")
    @SuppressWarnings("unchecked")
    void noKeywordKeepsSalesSort() {
        ArgumentCaptor<Page<Product>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        service.page(query(null, null, 12L));

        QueryWrapper<Product> wrapper = captureWrapper(pageCaptor);
        String sql = wrapper.getSqlSegment();
        assertTrue(sql.contains("sales DESC"), sql);
        assertTrue(sql.contains("id DESC"), sql);
        assertFalse(sql.contains("MATCH"), sql);
    }

    @Test
    @DisplayName("单字关键词退回 LIKE（ngram 不支持单字）")
    @SuppressWarnings("unchecked")
    void singleCharFallsBackToLike() {
        ArgumentCaptor<Page<Product>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        service.page(query("梨", null, 12L));

        QueryWrapper<Product> wrapper = captureWrapper(pageCaptor);
        String sql = wrapper.getSqlSegment();
        assertTrue(sql.toUpperCase().contains("LIKE"), sql);
        assertFalse(sql.contains("MATCH"), sql);
    }
}
