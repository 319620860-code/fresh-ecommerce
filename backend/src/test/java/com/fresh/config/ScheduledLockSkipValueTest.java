package com.fresh.config;

import com.fresh.common.ScheduledLocked;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 定时任务互斥切面「抢锁失败」分支单测。
 *
 * <p>原实现在跳过执行时一律 {@code return null}。对 {@code void} 任务无害，但对声明成
 * {@code int} 的任务（{@code ExpiryWriteOffTask.autoWriteOff} / {@code ColdChainServiceImpl.mockSample}）
 * Spring 会抛 {@code AopInvocationException: Null return value from advice does not match primitive
 * return type}——多副本部署时抢不到锁的那台每轮都炸，到期报废与冷链采样在副本上等于没跑，
 * 日志里只剩一条看不懂的调度异常。这里把「跳过＝按返回类型补默认值」钉成判据。</p>
 */
class ScheduledLockSkipValueTest {

    /** 被切面环绕的目标类：int / void / boolean 三种返回类型各一个 */
    static class Fixture {
        @ScheduledLocked(key = "test-int")
        public int writeOff() {
            return 7;
        }

        @ScheduledLocked(key = "test-void")
        public void scan() {
        }

        @ScheduledLocked(key = "test-boolean")
        public boolean sample() {
            return true;
        }
    }

    /** 造一个「锁已被别的实例持有」的切面：SET NX 返回 false，任务应当被跳过 */
    private ScheduledLockAspect aspectWithoutLock() {
        ScheduledLockAspect aspect = new ScheduledLockAspect();
        ReflectionTestUtils.setField(aspect, "enabled", true);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        ReflectionTestUtils.setField(aspect, "redisTemplate", redis);
        return aspect;
    }

    private ProceedingJoinPoint joinPoint(Method method) {
        MethodSignature sig = mock(MethodSignature.class);
        when(sig.getMethod()).thenReturn(method);
        when(sig.getReturnType()).thenReturn(method.getReturnType());
        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        when(pjp.getSignature()).thenReturn(sig);
        return pjp;
    }

    @Test
    @DisplayName("int 任务抢不到锁时返回 0（本轮处理 0 条），而不是抛 AopInvocationException")
    void primitiveIntSkipsWithZero() throws Throwable {
        ProceedingJoinPoint pjp = joinPoint(Fixture.class.getMethod("writeOff"));
        assertEquals(0, aspectWithoutLock().runExclusively(pjp));
        verify(pjp, never()).proceed();
    }

    @Test
    @DisplayName("boolean 任务返回 false、void 任务返回 null，同样不炸")
    void otherReturnTypes() throws Throwable {
        ScheduledLockAspect aspect = aspectWithoutLock();
        assertEquals(false, aspect.runExclusively(joinPoint(Fixture.class.getMethod("sample"))));
        assertNull(aspect.runExclusively(joinPoint(Fixture.class.getMethod("scan"))));
    }

    @Test
    @DisplayName("开关关掉时不加锁直接执行，任务返回值原样透出")
    void disabledRunsThrough() throws Throwable {
        ScheduledLockAspect aspect = new ScheduledLockAspect();
        ReflectionTestUtils.setField(aspect, "enabled", false);
        ProceedingJoinPoint pjp = joinPoint(Fixture.class.getMethod("writeOff"));
        when(pjp.proceed()).thenReturn(7);
        assertEquals(7, aspect.runExclusively(pjp));
        verify(pjp).proceed();
    }
}
