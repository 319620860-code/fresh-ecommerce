package com.fresh.service.impl;

import com.fresh.common.BizException;
import com.fresh.entity.Product;
import com.fresh.entity.TemperatureRecord;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.ColdChainService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * D3 品质可视化单测：coldChainRecords ——
 * 非冷链返回空 / 下架商品拒绝 / 冷链商品取采样并转时间正序。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProductColdChainTest {

    @Mock private ProductMapper productMapper;
    @Mock private ColdChainService coldChainService;

    private ProductServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ProductServiceImpl();
        inject(service, "productMapper", productMapper);
        inject(service, "coldChainService", coldChainService);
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

    private Product product(Integer coldChainRequired, Integer status) {
        Product p = new Product();
        p.setId(10L);
        p.setName("冰鲜三文鱼");
        p.setColdChainRequired(coldChainRequired);
        p.setStatus(status);
        return p;
    }

    /** 非冷链商品：直接返回空列表，不查温控表。 */
    @Test
    void nonColdChainReturnsEmpty() {
        when(productMapper.selectById(10L)).thenReturn(product(0, 1));

        List<com.fresh.dto.TemperaturePointVO> records = service.coldChainRecords(10L, 24);

        assertTrue(records.isEmpty());
        verify(coldChainService, never()).recent(anyLong(), anyInt());
    }

    /** 下架商品：拒绝访问（与详情接口同一准入口径）。 */
    @Test
    void offShelfProductRejected() {
        when(productMapper.selectById(10L)).thenReturn(product(1, 0));

        assertThrows(BizException.class, () -> service.coldChainRecords(10L, 24));
    }

    /** 冷链商品：取采样并从「时间倒序」转为「时间正序」，供 C 端曲线直接绘制。 */
    @Test
    void coldChainRecordsReversedToChronological() {
        when(productMapper.selectById(10L)).thenReturn(product(1, 1));
        // coldChainService.recent 返回时间倒序（最新在前）
        LocalDateTime base = LocalDateTime.now();
        List<TemperatureRecord> desc = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            TemperatureRecord r = new TemperatureRecord();
            r.setProductId(10L);
            r.setZone("COLD");
            r.setTemp(BigDecimal.valueOf(2.0 + i * 0.1));
            r.setRecordedAt(base.minusMinutes((i + 1) * 5L)); // i=0 最新（5 分钟前），i=2 最早（15 分钟前）
            desc.add(r);
        }
        when(coldChainService.recent(10L, 24)).thenReturn(desc);

        List<com.fresh.dto.TemperaturePointVO> records = service.coldChainRecords(10L, 24);

        assertEquals(3, records.size());
        assertTrue(records.get(0).getRecordedAt().isBefore(records.get(2).getRecordedAt()),
                "返回结果应为时间正序（最早采样在前）");
    }
}
