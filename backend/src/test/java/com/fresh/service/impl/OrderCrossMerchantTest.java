package com.fresh.service.impl;

import com.fresh.common.BizException;
import com.fresh.dto.OrderLine;
import com.fresh.entity.Address;
import com.fresh.entity.Product;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.ProductMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * H3：订单模型只有一个 merchant_id，跨店混合下单必须在下单入口被拒绝。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderCrossMerchantTest {

    @Mock private AddressMapper addressMapper;
    @Mock private ProductMapper productMapper;

    @Test
    @DisplayName("同一订单包含两个店铺的商品 → 下单被拒并提示分店铺下单")
    void mixedMerchantOrderIsRejected() throws Exception {
        OrderServiceImpl service = new OrderServiceImpl();
        inject(service, "addressMapper", addressMapper);
        inject(service, "productMapper", productMapper);

        Address address = new Address();
        address.setId(1L);
        address.setUserId(9L);
        when(addressMapper.selectById(1L)).thenReturn(address);
        when(productMapper.selectBatchIds(any())).thenReturn(List.of(
                product(1L, 100L), product(2L, 200L)));

        BizException ex = assertThrows(BizException.class, () -> service.createFromLines(
                9L, 1L,
                List.of(new OrderLine(1L, 1, null), new OrderLine(2L, 1, null)),
                null));

        assertTrue(ex.getMessage().contains("多个店铺"), ex.getMessage());
        assertTrue(ex.getMessage().contains("分店铺"), ex.getMessage());
    }

    private void inject(OrderServiceImpl service, String name, Object value) throws Exception {
        Field field = OrderServiceImpl.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    private Product product(Long id, Long merchantId) {
        Product p = new Product();
        p.setId(id);
        p.setMerchantId(merchantId);
        p.setName("商品" + id);
        p.setStatus(1);
        return p;
    }
}
