package com.fresh.service.impl;

import com.fresh.common.BizException;
import com.fresh.dto.PromotionLine;
import com.fresh.dto.PromotionResult;
import com.fresh.entity.CouponTemplate;
import com.fresh.entity.MemberLevel;
import com.fresh.entity.Product;
import com.fresh.entity.User;
import com.fresh.entity.UserCoupon;
import com.fresh.mapper.CouponTemplateMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MemberLevelMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.UserCouponMapper;
import com.fresh.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

/**
 * R-05 回归测试：定向折扣券必须按「适用商品小计」计算，严禁按全单商品总额打折。
 * <p>
 * 缺陷原状：PromotionServiceImpl 曾用 productTotal（全单）作为 DISCOUNT 券折扣基数，
 * 且满减门槛也按全单判断——订单里只要含一件定向商品，折扣就打在全单上，造成超付资损。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PromotionServiceImplCouponScopeTest {

    @Mock private ProductMapper productMapper;
    @Mock private DiscountReminderMapper discountReminderMapper;
    @Mock private UserMapper userMapper;
    @Mock private UserCouponMapper userCouponMapper;
    @Mock private CouponTemplateMapper couponTemplateMapper;
    @Mock private MemberLevelMapper memberLevelMapper;

    private PromotionServiceImpl service;

    @BeforeEach
    void setUp() {
        // 单测不启动 Spring，MyBatis-Plus 的 Lambda 列名解析依赖 TableInfoHelper 的全局缓存；
        // 不显式初始化的话，本套件单独跑（-Dtest=… 或 CI 分片）会全部报
        // 「can not find lambda cache for this entity [DiscountReminder]」——
        // 全量跑时却被别的测试顺手建好缓存而变绿，等于测试对执行顺序有依赖。
        initTableInfo(com.fresh.entity.Product.class);
        initTableInfo(com.fresh.entity.DiscountReminder.class);
        initTableInfo(CouponTemplate.class);
        initTableInfo(UserCoupon.class);
        initTableInfo(MemberLevel.class);
        initTableInfo(User.class);
        service = new PromotionServiceImpl();
        inject(service, "productMapper", productMapper);
        inject(service, "discountReminderMapper", discountReminderMapper);
        inject(service, "userMapper", userMapper);
        inject(service, "userCouponMapper", userCouponMapper);
        inject(service, "couponTemplateMapper", couponTemplateMapper);
        inject(service, "memberLevelMapper", memberLevelMapper);
    }

    private static void initTableInfo(Class<?> entity) {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                entity);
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

    private Product product(Long id, Long categoryId, String price) {
        Product p = new Product();
        p.setId(id);
        p.setCategoryId(categoryId);
        p.setPrice(new BigDecimal(price));
        p.setStatus(1);
        return p;
    }

    private CouponTemplate discountCoupon(Long id, String scope, String scopeIds, String rate) {
        CouponTemplate t = new CouponTemplate();
        t.setId(id);
        t.setName("定向折扣券");
        t.setType("DISCOUNT");
        t.setDiscountRate(new BigDecimal(rate));
        t.setDiscountCap(BigDecimal.ZERO);
        t.setThreshold(BigDecimal.ZERO);
        t.setScope(scope);
        t.setScopeIds(scopeIds);
        t.setStatus(1);
        return t;
    }

    private CouponTemplate fullReductionCoupon(Long id, String scope, String scopeIds, String threshold, String amount) {
        CouponTemplate t = new CouponTemplate();
        t.setId(id);
        t.setName("定向满减券");
        t.setType("FULL_REDUCTION");
        t.setAmount(new BigDecimal(amount));
        t.setThreshold(new BigDecimal(threshold));
        t.setScope(scope);
        t.setScopeIds(scopeIds);
        t.setStatus(1);
        return t;
    }

    private UserCoupon userCoupon(Long id, Long userId, Long templateId) {
        UserCoupon uc = new UserCoupon();
        uc.setId(id);
        uc.setUserId(userId);
        uc.setTemplateId(templateId);
        uc.setStatus("UNUSED");
        return uc;
    }

    private void stubBase(Long userId, Product... products) {
        User u = new User();
        u.setId(userId);
        u.setMemberLevelId(1L);
        when(userMapper.selectById(userId)).thenReturn(u);
        MemberLevel level = new MemberLevel();
        level.setDiscountRate(BigDecimal.ONE);
        when(memberLevelMapper.selectById(1L)).thenReturn(level);
        when(productMapper.selectBatchIds(anyList()))
                .thenReturn(List.of(products));
        when(discountReminderMapper.selectList(any())).thenReturn(List.of());
        when(userCouponMapper.selectList(any())).thenReturn(List.of());
    }

    private PromotionLine line(Long productId, int qty) {
        PromotionLine l = new PromotionLine();
        l.setProductId(productId);
        l.setQuantity(qty);
        return l;
    }

    /** 核心回归：定向折扣券只对定向商品小计打折，不带全单。 */
    @Test
    void discountCouponAppliesToScopeSubtotalOnly() {
        Product scoped = product(10L, 1L, "100.00");
        Product other = product(20L, 2L, "100.00");
        stubBase(1L, scoped, other);
        when(userCouponMapper.selectById(500L)).thenReturn(userCoupon(500L, 1L, 900L));
        when(couponTemplateMapper.selectById(900L)).thenReturn(discountCoupon(900L, "PRODUCT", "10", "0.90"));

        PromotionResult r = service.calculate(1L, List.of(line(10L, 1), line(20L, 1)), List.of(500L), false);

        assertEquals(new BigDecimal("200.00"), r.getProductTotal());
        // 9 折仅作用于商品 10 的 100 元小计 → 优惠 10 元；若按全单算会错误地优惠 18/20 元
        assertEquals(new BigDecimal("10.00"), r.getCouponDiscount());
        assertEquals(new BigDecimal("190.00"), r.getPayable());
    }

    /** 分类定向同理：仅命中分类的行参与折扣基数。 */
    @Test
    void categoryScopedCouponUsesMatchedCategorySubtotal() {
        Product cat1a = product(10L, 1L, "50.00");
        Product cat1b = product(11L, 1L, "50.00");
        Product cat2 = product(20L, 2L, "100.00");
        stubBase(1L, cat1a, cat1b, cat2);
        when(userCouponMapper.selectById(501L)).thenReturn(userCoupon(501L, 1L, 901L));
        when(couponTemplateMapper.selectById(901L)).thenReturn(discountCoupon(901L, "CATEGORY", "1", "0.80"));

        PromotionResult r = service.calculate(1L,
                List.of(line(10L, 2), line(11L, 1), line(20L, 1)), List.of(501L), false);

        assertEquals(new BigDecimal("250.00"), r.getProductTotal());
        // 分类 1 小计 = 50×2 + 50 = 150，8 折优惠 30 元；全单错误算法会优惠 50 元
        assertEquals(new BigDecimal("30.00"), r.getCouponDiscount());
    }

    /** 满减券门槛按适用商品小计判断：定向商品不够门槛即拒用。 */
    @Test
    void fullReductionThresholdUsesScopeSubtotal() {
        Product scoped = product(10L, 1L, "30.00");
        Product other = product(20L, 2L, "100.00");
        stubBase(1L, scoped, other);
        when(userCouponMapper.selectById(502L)).thenReturn(userCoupon(502L, 1L, 902L));
        when(couponTemplateMapper.selectById(902L))
                .thenReturn(fullReductionCoupon(902L, "PRODUCT", "10", "50", "5"));

        BizException ex = assertThrows(BizException.class,
                () -> service.calculate(1L, List.of(line(10L, 1), line(20L, 1)), List.of(502L), false));
        assertTrue(ex.getMessage().contains("适用商品未满"));
    }

    /** 满减券门槛达标时正常抵扣（固定面额不受小计影响）。 */
    @Test
    void fullReductionPassesWhenScopeSubtotalMeetsThreshold() {
        Product scoped = product(10L, 1L, "60.00");
        Product other = product(20L, 2L, "40.00");
        stubBase(1L, scoped, other);
        when(userCouponMapper.selectById(503L)).thenReturn(userCoupon(503L, 1L, 903L));
        when(couponTemplateMapper.selectById(903L))
                .thenReturn(fullReductionCoupon(903L, "PRODUCT", "10", "50", "5"));

        PromotionResult r = service.calculate(1L, List.of(line(10L, 1), line(20L, 1)), List.of(503L), false);

        assertEquals(new BigDecimal("5.00"), r.getCouponDiscount());
        assertEquals(new BigDecimal("95.00"), r.getPayable());
    }

    /** 向后兼容：ALL 券行为不变（折扣基数 = 全单）。 */
    @Test
    void allScopeCouponKeepsWholeOrderBase() {
        Product a = product(10L, 1L, "100.00");
        Product b = product(20L, 2L, "100.00");
        stubBase(1L, a, b);
        when(userCouponMapper.selectById(504L)).thenReturn(userCoupon(504L, 1L, 904L));
        when(couponTemplateMapper.selectById(904L)).thenReturn(discountCoupon(904L, "ALL", null, "0.90"));

        PromotionResult r = service.calculate(1L, List.of(line(10L, 1), line(20L, 1)), List.of(504L), false);

        // 全单 200 元，9 折优惠 20 元（ALL 券基数 = 全单，行为与修复前一致）
        assertEquals(new BigDecimal("20.00"), r.getCouponDiscount());
    }

    /** 折扣封顶对定向小计生效。 */
    @Test
    void discountCapAppliesToScopeSubtotal() {
        Product scoped = product(10L, 1L, "100.00");
        stubBase(1L, scoped);
        CouponTemplate tpl = discountCoupon(905L, "PRODUCT", "10", "0.50");
        tpl.setDiscountCap(new BigDecimal("20.00"));
        when(userCouponMapper.selectById(505L)).thenReturn(userCoupon(505L, 1L, 905L));
        when(couponTemplateMapper.selectById(905L)).thenReturn(tpl);

        PromotionResult r = service.calculate(1L, List.of(line(10L, 1)), List.of(505L), false);

        assertEquals(new BigDecimal("20.00"), r.getCouponDiscount());
    }

    /** 可用券列表：定向商品不在订单内时，该券不应被列为可用。 */
    @Test
    void availableCouponsExcludesCouponWhenScopeProductAbsent() {
        Product other = product(20L, 2L, "100.00");
        stubBase(1L, other);
        // availableCoupons 内部经 selectBatchIds 载入模板
        when(userCouponMapper.selectList(any())).thenReturn(List.of(userCoupon(506L, 1L, 906L)));
        when(couponTemplateMapper.selectBatchIds(anyList()))
                .thenReturn(List.of(discountCoupon(906L, "PRODUCT", "10", "0.90")));

        PromotionResult r = service.calculate(1L, List.of(line(20L, 1)), List.of(), false);

        assertTrue(r.getAvailableCoupons().isEmpty(),
                "定向商品 10 不在订单中，券 906 不应出现在可用列表");
    }

    /** 可用券列表：订单含定向商品且达到门槛时应列出，并透出 scope 供前端规则前置。 */
    @Test
    void availableCouponsIncludesScopedCouponWithScopeExposed() {
        Product scoped = product(10L, 1L, "100.00");
        stubBase(1L, scoped);
        when(userCouponMapper.selectList(any())).thenReturn(List.of(userCoupon(507L, 1L, 907L)));
        when(couponTemplateMapper.selectBatchIds(anyList()))
                .thenReturn(List.of(discountCoupon(907L, "PRODUCT", "10", "0.90")));

        PromotionResult r = service.calculate(1L, List.of(line(10L, 1)), List.of(), false);

        assertEquals(1, r.getAvailableCoupons().size());
        assertEquals("PRODUCT", r.getAvailableCoupons().get(0).getScope());
        assertEquals("10", r.getAvailableCoupons().get(0).getScopeIds());
    }
}
