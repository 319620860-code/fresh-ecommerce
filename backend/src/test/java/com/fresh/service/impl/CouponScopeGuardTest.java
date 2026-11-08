package com.fresh.service.impl;

import com.fresh.common.BizException;
import com.fresh.dto.AdminCouponForm;
import com.fresh.entity.CouponTemplate;
import com.fresh.mapper.CouponTemplateMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 建券入口的适用范围守卫（R-05）：定向券必须如实落 scope / scopeIds。
 *
 * 读侧 PromotionServiceImplCouponScopeTest 已覆盖「门槛与减免基数按适用商品小计」，
 * 但创建入口没有断言——演示镜像正是因为入口把 scope 写死 'ALL'，让读侧的正确逻辑
 * 整体退化成「一件定向商品带全单打折」的资损路径（镜像侧同规则见 routes/admin.js，
 * 回归见 tests/coupon_scope_check.cjs）。入口与读侧必须各有一道断言，缺一侧就是假绿。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CouponScopeGuardTest {

    @Mock private CouponTemplateMapper couponTemplateMapper;
    @Mock private com.fresh.service.OpsAuditService opsAuditService;

    private CouponServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new CouponServiceImpl();
        ReflectionTestUtils.setField(service, "couponTemplateMapper", couponTemplateMapper);
        ReflectionTestUtils.setField(service, "opsAuditService", opsAuditService);
    }

    private AdminCouponForm form(String scope, String scopeIds) {
        AdminCouponForm f = new AdminCouponForm();
        f.setName("定向券" + System.nanoTime() % 1000);
        f.setType("FULL_REDUCTION");
        f.setThreshold(BigDecimal.ZERO);
        f.setAmount(new BigDecimal("5"));
        f.setScope(scope);
        f.setScopeIds(scopeIds);
        return f;
    }

    private CouponTemplate captured() {
        ArgumentCaptor<CouponTemplate> cap = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(couponTemplateMapper).insert(cap.capture());
        return cap.getValue();
    }

    @Test
    @DisplayName("非法 scope 值被拒，不落库")
    void rejectsUnknownScope() {
        BizException e = assertThrows(BizException.class, () -> service.createTemplate(form("WHOLE_ORDER", "3"), 1L));
        assertTrue(e.getMessage().contains("适用范围不合法"), e.getMessage());
        verify(couponTemplateMapper, never()).insert(any(CouponTemplate.class));
    }

    @Test
    @DisplayName("指定分类券不给分类 id 被拒（不能静默退化成全场券）")
    void categoryScopeRequiresIds() {
        assertTrue(assertThrows(BizException.class, () -> service.createTemplate(form("CATEGORY", null), 1L))
                .getMessage().contains("请选择适用的商品分类"));
        verify(couponTemplateMapper, never()).insert(any(CouponTemplate.class));
    }

    @Test
    @DisplayName("指定商品券不给商品 id 被拒")
    void productScopeRequiresIds() {
        assertTrue(assertThrows(BizException.class, () -> service.createTemplate(form("PRODUCT", "  "), 1L))
                .getMessage().contains("请选择适用的商品"));
    }

    @Test
    @DisplayName("范围 id 必须是数字（防注入与脏引用）")
    void scopeIdsMustBeNumeric() {
        assertTrue(assertThrows(BizException.class, () -> service.createTemplate(form("PRODUCT", "3,abc"), 1L))
                .getMessage().contains("适用范围 id 不合法"));
        verify(couponTemplateMapper, never()).insert(any(CouponTemplate.class));
    }

    @Test
    @DisplayName("定向券如实落库 scope 与 scopeIds")
    void storesScopeAndIds() {
        service.createTemplate(form("CATEGORY", "3, 4"), 1L);
        CouponTemplate t = captured();
        assertEquals("CATEGORY", t.getScope());
        assertEquals("3,4", t.getScopeIds(), "逗号分隔并去空白");
    }

    @Test
    @DisplayName("全场券一律清空 scopeIds（不接受残留范围，避免范围与 scope 自相矛盾）")
    void allScopeClearsIds() {
        service.createTemplate(form("ALL", "7,8"), 1L);
        CouponTemplate t = captured();
        assertEquals("ALL", t.getScope());
        assertNull(t.getScopeIds());
    }

    @Test
    @DisplayName("scope 缺省按 ALL 处理（老客户端不传该字段仍能建券）")
    void blankScopeDefaultsToAll() {
        service.createTemplate(form(null, null), 1L);
        assertEquals("ALL", captured().getScope());
    }
}
