package com.fresh.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.BizException;
import com.fresh.dto.BlindBoxForm;
import com.fresh.entity.Merchant;
import com.fresh.mapper.BlindBoxItemMapper;
import com.fresh.mapper.BlindBoxMapper;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.MerchantMapper;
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

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 盲盒商家侧的过审门。商家中心其余入口都以 merchant.audit_status = APPROVED 为前置，
 * 盲盒三条路由曾经只查「有没有店铺」，未过审账号即可建盒、上下架——与平台审核结论口径不一致。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BlindBoxMerchantAuditGateTest {

    @Mock private BlindBoxMapper blindBoxMapper;
    @Mock private BlindBoxItemMapper blindBoxItemMapper;
    @Mock private ProductMapper productMapper;
    @Mock private CategoryMapper categoryMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private OrderService orderService;
    @Mock private PresaleActivityMapper presaleActivityMapper;

    private BlindBoxService service;

    @BeforeEach
    void setUp() {
        initTableInfo(Merchant.class);
        initTableInfo(com.fresh.entity.BlindBox.class);
        service = new BlindBoxService();
        inject(service, "blindBoxMapper", blindBoxMapper);
        inject(service, "blindBoxItemMapper", blindBoxItemMapper);
        inject(service, "productMapper", productMapper);
        inject(service, "categoryMapper", categoryMapper);
        inject(service, "merchantMapper", merchantMapper);
        inject(service, "orderService", orderService);
        inject(service, "presaleActivityMapper", presaleActivityMapper);
    }

    private static void initTableInfo(Class<?> entity) {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), entity);
    }

    private static void inject(Object target, String field, Object value) {
        try {
            var f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            f.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private void merchant(String auditStatus) {
        Merchant m = new Merchant();
        m.setId(7L);
        m.setUserId(88L);
        m.setAuditStatus(auditStatus);
        when(merchantMapper.selectOne(any())).thenReturn(m);
    }

    @Test
    @DisplayName("未过审账号读自己的盲盒列表被拒")
    void merchantListRejectsUnapproved() {
        merchant("PENDING");

        BizException e = assertThrows(BizException.class, () -> service.merchantList(88L));
        assertEquals("商家店铺尚未通过平台审核，暂无法使用商家中心", e.getMessage());
    }

    @Test
    @DisplayName("未过审账号建盒被拒")
    void createRejectsUnapproved() {
        merchant("PENDING");
        BlindBoxForm form = new BlindBoxForm();
        form.setTitle("临期盲盒");
        BlindBoxForm.Item item = new BlindBoxForm.Item();
        item.setProductId(1L);
        item.setQuantity(1);
        form.setItems(List.of(item));

        BizException e = assertThrows(BizException.class, () -> service.create(88L, form));
        assertEquals("商家店铺尚未通过平台审核，暂无法使用商家中心", e.getMessage());
    }

    @Test
    @DisplayName("审核被驳回账号上下架被拒")
    void updateStatusRejectsRejected() {
        merchant("REJECTED");

        BizException e = assertThrows(BizException.class, () -> service.updateStatus(88L, 1L, 1));
        assertEquals("商家店铺尚未通过平台审核，暂无法使用商家中心", e.getMessage());
    }

    @Test
    @DisplayName("已过审账号不受影响")
    void approvedMerchantPasses() {
        merchant("APPROVED");
        when(blindBoxMapper.selectList(any())).thenReturn(List.of());

        assertEquals(List.of(), service.merchantList(88L));
    }
}
