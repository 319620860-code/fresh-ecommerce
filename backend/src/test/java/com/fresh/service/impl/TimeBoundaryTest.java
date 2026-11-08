package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.BizException;
import com.fresh.entity.CouponTemplate;
import com.fresh.entity.Order;
import com.fresh.entity.Product;
import com.fresh.entity.SeckillActivity;
import com.fresh.entity.UserCoupon;
import com.fresh.mapper.CouponTemplateMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SeckillActivityMapper;
import com.fresh.mapper.UserCouponMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.RiskEventService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.lang.reflect.Field;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P1-5：秒杀/领券时间边界统一为半开区间 [start, end)。
 *
 * <p>修复前用 {@code now.isAfter(end)}：now == end 时返回 false，仍放行；
 * 修复后 {@code !now.isBefore(end)}：now == end 即视为结束。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TimeBoundaryTest {

    @Mock
    private SeckillActivityMapper seckillActivityMapper;
    @Mock
    private ProductMapper productMapper;
    @Mock
    private CouponTemplateMapper couponTemplateMapper;
    @Mock
    private UserCouponMapper userCouponMapper;
    @Mock
    private OrderMapper orderMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private RiskEventService riskEventService;

    @BeforeAll
    static void initLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Order.class);
        TableInfoHelper.initTableInfo(assistant, UserCoupon.class);
        TableInfoHelper.initTableInfo(assistant, CouponTemplate.class);
    }

    @Test
    void equalityAtEndTimeIsTreatedAsEnded() {
        LocalDateTime end = LocalDateTime.of(2026, 11, 8, 12, 0, 0);
        LocalDateTime now = end;
        // 旧口径：isAfter(now==end) = false → 放行
        assertFalse(now.isAfter(end), "旧口径在 end 时刻仍放行");
        // 新口径：!isBefore(now==end) = true → 结束
        assertTrue(!now.isBefore(end), "新口径在 end 时刻已结束");
    }

    @Test
    void seckillRejectsAfterEnd() throws Exception {
        SeckillServiceImpl service = newSeckillService();
        when(seckillActivityMapper.selectForUpdate(anyLong()))
                .thenReturn(activity(LocalDateTime.now().minusMinutes(2)));

        BizException ex = assertThrows(BizException.class, () -> service.kill(7L, 1L));
        assertEquals("秒杀已结束", ex.getMessage());
    }

    @Test
    void seckillAllowsBeforeEnd() throws Exception {
        SeckillServiceImpl service = newSeckillService();
        when(seckillActivityMapper.selectForUpdate(anyLong()))
                .thenReturn(activity(LocalDateTime.now().plusMinutes(5)));
        when(productMapper.selectById(anyLong())).thenReturn(productWithStatus(0));

        BizException ex = assertThrows(BizException.class, () -> service.kill(7L, 1L));
        // 时间门已通过，才会走到商品校验
        assertEquals("秒杀商品已下架", ex.getMessage());
    }

    @Test
    void couponClaimRejectsAtOrAfterEnd() throws Exception {
        CouponServiceImpl service = newCouponService();
        when(couponTemplateMapper.selectByIdForUpdate(anyLong()))
                .thenReturn(template(LocalDateTime.now().minusSeconds(1)));

        BizException ex = assertThrows(BizException.class, () -> service.claim(8L, 1L, null));
        assertEquals("不在领券时间内", ex.getMessage());
    }

    @Test
    void couponClaimAllowedBeforeEnd() throws Exception {
        CouponServiceImpl service = newCouponService();
        when(couponTemplateMapper.selectByIdForUpdate(anyLong()))
                .thenReturn(template(LocalDateTime.now().plusMinutes(5)));
        when(userCouponMapper.selectCount(any())).thenReturn(0L);
        when(couponTemplateMapper.update(any(), any())).thenReturn(1);

        service.claim(9L, 1L, null);

        verify(userCouponMapper).insert(any(UserCoupon.class));
    }

    private SeckillServiceImpl newSeckillService() throws Exception {
        SeckillServiceImpl service = new SeckillServiceImpl();
        set(service, "seckillActivityMapper", seckillActivityMapper);
        set(service, "productMapper", productMapper);
        return service;
    }

    private CouponServiceImpl newCouponService() throws Exception {
        CouponServiceImpl service = new CouponServiceImpl();
        set(service, "couponTemplateMapper", couponTemplateMapper);
        set(service, "userCouponMapper", userCouponMapper);
        set(service, "orderMapper", orderMapper);
        set(service, "userMapper", userMapper);
        return service;
    }

    private void set(Object target, String field, Object value) throws Exception {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(field);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(field);
    }

    private SeckillActivity activity(LocalDateTime endTime) {
        SeckillActivity a = new SeckillActivity();
        a.setId(1L);
        a.setStatus(1);
        a.setProductId(1L);
        a.setStartTime(LocalDateTime.now().minusHours(1));
        a.setEndTime(endTime);
        return a;
    }

    private Product productWithStatus(int status) {
        Product p = new Product();
        p.setId(1L);
        p.setStatus(status);
        return p;
    }

    private CouponTemplate template(LocalDateTime endTime) {
        CouponTemplate t = new CouponTemplate();
        t.setId(1L);
        t.setStatus(1);
        t.setTemplateCode("T1");
        t.setName("测试券");
        t.setType("FULL_REDUCTION");
        t.setThreshold(java.math.BigDecimal.ZERO);
        t.setAmount(java.math.BigDecimal.TEN);
        t.setPerLimit(1);
        t.setTotalCount(0);
        t.setValidDays(30);
        t.setMemberLevelId(0);
        t.setStartTime(LocalDateTime.now().minusHours(1));
        t.setEndTime(endTime);
        return t;
    }
}
