package com.fresh.config;

import com.fresh.common.ScheduledLocked;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 定时任务分布式互斥切面：多副本部署时同一任务只在一个实例执行，避免重复扣库存/重复发通知。
 *
 * <p>降级策略：</p>
 * <ul>
 *   <li>未引入 Redis 连接（单机/演示）→ 直接执行，行为与改造前一致；</li>
 *   <li>Redis 运行期不可用 → 记一次告警后直接执行（可用性优先，不因缓存故障阻断业务任务）。</li>
 * </ul>
 */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ScheduledLockAspect {

    private static final Logger log = LoggerFactory.getLogger(ScheduledLockAspect.class);
    private static final String KEY_PREFIX = "fresh:sched:lock:";
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    @Autowired(required = false)
    private StringRedisTemplate redisTemplate;

    @Value("${scheduled.lock.enabled:true}")
    private boolean enabled;

    private final Set<String> warnedKeys = ConcurrentHashMap.newKeySet();

    @Around("@annotation(com.fresh.common.ScheduledLocked)")
    public Object runExclusively(ProceedingJoinPoint pjp) throws Throwable {
        ScheduledLocked locked = resolveAnnotation(pjp);
        if (locked == null || !enabled) {
            return pjp.proceed();
        }
        String key = KEY_PREFIX + (locked.key().isBlank()
                ? pjp.getSignature().toShortString() : locked.key());
        String token = UUID.randomUUID().toString();
        if (!tryLock(key, token, Duration.ofSeconds(locked.ttlSeconds()))) {
            log.debug("定时任务锁被其他实例持有，本实例跳过: {}", key);
            return skipValue(pjp);
        }
        try {
            return pjp.proceed();
        } finally {
            unlock(key, token);
        }
    }

    /**
     * 跳过本轮时按方法返回类型补默认值。
     *
     * <p>直接 {@code return null} 对 {@code void} 任务没事，但对声明成 {@code int} 的任务
     * （{@code ExpiryWriteOffTask.autoWriteOff} / {@code ColdChainServiceImpl.mockSample}）会被
     * Spring 判成 {@code AopInvocationException: Null return value from advice does not match
     * primitive return type}——多实例抢锁失败的那台每轮都抛异常，报废与冷链采样在副本上等于没跑。
     * 数值型返回「本轮处理 0 条」正是跳过时的正确语义。</p>
     */
    private Object skipValue(ProceedingJoinPoint pjp) {
        Class<?> rt = ((MethodSignature) pjp.getSignature()).getReturnType();
        if (!rt.isPrimitive() || rt == void.class) {
            return null;
        }
        if (rt == boolean.class) {
            return false;
        }
        if (rt == char.class) {
            return (char) 0;
        }
        if (rt == byte.class) {
            return (byte) 0;
        }
        if (rt == short.class) {
            return (short) 0;
        }
        if (rt == long.class) {
            return 0L;
        }
        if (rt == float.class) {
            return 0f;
        }
        if (rt == double.class) {
            return 0d;
        }
        return 0;
    }

    /** 兼容 CGLIB 代理：优先取声明方法上的注解，取不到再在目标类上找 */
    private ScheduledLocked resolveAnnotation(ProceedingJoinPoint pjp) {
        MethodSignature signature = (MethodSignature) pjp.getSignature();
        ScheduledLocked locked = signature.getMethod().getAnnotation(ScheduledLocked.class);
        if (locked != null) {
            return locked;
        }
        Method targetMethod = AopUtils.getMostSpecificMethod(signature.getMethod(), pjp.getTarget().getClass());
        return targetMethod.getAnnotation(ScheduledLocked.class);
    }

    private boolean tryLock(String key, String token, Duration ttl) {
        if (redisTemplate == null) {
            return true;
        }
        try {
            return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(key, token, ttl));
        } catch (Exception e) {
            warnOnce(key, e);
            return true;
        }
    }

    private void unlock(String key, String token) {
        if (redisTemplate == null) {
            return;
        }
        try {
            redisTemplate.execute(UNLOCK_SCRIPT, List.of(key), token);
        } catch (Exception e) {
            warnOnce(key, e);
        }
    }

    /** Redis 不可用时只告警一次，避免每个调度周期刷屏 */
    private void warnOnce(String key, Exception e) {
        if (warnedKeys.add(key)) {
            log.warn("Redis 不可用，定时任务锁降级为单实例执行（后续同类告警已折叠）: key={}, cause={}",
                    key, e.getMessage());
        }
    }
}
