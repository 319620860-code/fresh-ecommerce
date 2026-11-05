package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.CartItem;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.Product;
import com.fresh.mapper.CartItemMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.ProductMapper;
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
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 跨店合单支付：购物车允许混放多店铺商品（下单时按 merchantId 拆成店铺订单、一笔支付覆盖整组）。
 * 单店铺车的加购行为保持不变。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CartCrossMerchantTest {

    @Mock private CartItemMapper cartItemMapper;
    @Mock private ProductMapper productMapper;
    @Mock private PresaleActivityMapper presaleActivityMapper;
    @Mock private DiscountReminderMapper discountReminderMapper;

    private CartServiceImpl service;

    @BeforeEach
    void setUp() throws Exception {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CartItem.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), PresaleActivity.class);
        service = new CartServiceImpl();
        inject("cartItemMapper", cartItemMapper);
        inject("productMapper", productMapper);
        inject("presaleActivityMapper", presaleActivityMapper);
        inject("discountReminderMapper", discountReminderMapper);
    }

    @Test
    @DisplayName("跨店加购：已有 A 店商品时加入 B 店商品 → 允许（下单再按店铺拆单）")
    void addingDifferentMerchantProductIsAllowed() {
        when(productMapper.selectById(1L)).thenReturn(product(1L, 100L));
        when(presaleActivityMapper.selectCount(any())).thenReturn(0L);

        CartItem exist = new CartItem();
        exist.setId(5L);
        exist.setUserId(9L);
        exist.setProductId(2L);
        when(cartItemMapper.selectList(any())).thenReturn(List.of(exist));
        when(productMapper.selectBatchIds(any())).thenReturn(List.of(product(2L, 200L)));

        service.add(9L, 1L, 1);

        verify(cartItemMapper).insert(any(CartItem.class));
    }

    private void inject(String name, Object value) throws Exception {
        Field field = CartServiceImpl.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    private Product product(Long id, Long merchantId) {
        Product p = new Product();
        p.setId(id);
        p.setMerchantId(merchantId);
        p.setName("商品" + id);
        p.setStatus(1);
        p.setStock(10);
        return p;
    }
}
