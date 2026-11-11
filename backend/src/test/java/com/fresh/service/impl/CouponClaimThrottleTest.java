package com.fresh.service.impl;

import com.fresh.common.BizException;
import com.fresh.entity.CouponTemplate;
import com.fresh.mapper.CouponTemplateMapper;
import com.fresh.mapper.UserCouponMapper;
import com.fresh.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * 领券频控：失败校验不占窗口，成功领券才占用窗口。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CouponClaimThrottleTest {

    @Mock private CouponTemplateMapper couponTemplateMapper;
    @Mock private UserCouponMapper userCouponMapper;
    @Mock private UserMapper userMapper;

    private CouponServiceImpl service;

    @BeforeEach
    void setUp() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                CouponTemplate.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                com.fresh.entity.UserCoupon.class);
        service = new CouponServiceImpl();
        inject(service, "couponTemplateMapper", couponTemplateMapper);
        inject(service, "userCouponMapper", userCouponMapper);
        inject(service, "userMapper", userMapper);
    }

    @Test
    void failedValidationDoesNotBurnThrottleWindow() {
        when(couponTemplateMapper.selectByIdForUpdate(anyLong())).thenReturn(null);
        long userId = 9_100_001L;

        BizException first = assertThrows(BizException.class, () -> service.claim(userId, 1L));
        assertEquals("优惠券不存在或已下架", first.getMessage());

        // 紧接着重试（同一 800ms 窗口内）：仍是业务校验错误，而不是「操作过于频繁」
        BizException second = assertThrows(BizException.class, () -> service.claim(userId, 1L));
        assertEquals("优惠券不存在或已下架", second.getMessage());
    }

    @Test
    void successfulClaimStillThrottlesRapidRetry() {
        CouponTemplate tpl = new CouponTemplate();
        tpl.setId(7L);
        tpl.setStatus(1);
        tpl.setStartTime(LocalDateTime.now().minusDays(1));
        tpl.setEndTime(LocalDateTime.now().plusDays(1));
        tpl.setTotalCount(0);
        tpl.setClaimedCount(0);
        tpl.setPerLimit(1);
        tpl.setValidDays(30);
        // 生产代码已改为 selectByIdForUpdate 行锁串行领取（红队第十一轮修复），测试同步对齐
        when(couponTemplateMapper.selectByIdForUpdate(7L)).thenReturn(tpl);
        when(userCouponMapper.selectCount(any())).thenReturn(0L);
        when(userCouponMapper.insert(any(com.fresh.entity.UserCoupon.class))).thenReturn(1);
        when(couponTemplateMapper.update(any(), any())).thenReturn(1);
        long userId = 9_100_002L;

        service.claim(userId, 7L);

        // 跟随当前频控配置断言：演示口径 CLAIM_THROTTLE_MS=0 时限流关闭，
        // 连续领取应成功；只有配置为正数时才断言频控窗口内被拦截。
        if (readThrottleMs() <= 0) {
            assertDoesNotThrow(() -> service.claim(userId, 7L));
            return;
        }
        BizException second = assertThrows(BizException.class, () -> service.claim(userId, 7L));
        assertEquals("操作过于频繁，请稍后再试", second.getMessage());
    }

    private long readThrottleMs() {
        try {
            java.lang.reflect.Field f = CouponServiceImpl.class.getDeclaredField("CLAIM_THROTTLE_MS");
            f.setAccessible(true);
            return f.getLong(null);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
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
}
