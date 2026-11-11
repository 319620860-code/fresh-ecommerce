package com.fresh.config;

import com.fresh.common.ScheduledLocked;
import jakarta.annotation.PreDestroy;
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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
    /** 续租脚本：只有仍持有同一 token 时才延长 TTL，避免删掉/覆盖其他实例的锁 */
    private static final DefaultRedisScript<Long> RENEW_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('expire', KEYS[1], ARGV[2]) else return 0 end",
            Long.class);

    @Autowired(required = false)
    private StringRedisTemplate redisTemplate;

    @Value("${scheduled.lock.enabled:true}")
    private boolean enabled;

    private final Set<String> warnedKeys = ConcurrentHashMap.newKeySet();

    /** 守护线程只做 Redis 续租，不占用 Spring 调度线程池 */
    private final ScheduledExecutorService renewExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "sched-lock-renewer");
        thread.setDaemon(true);
        return thread;
    });

    @PreDestroy
    void shutdownRenewer() {
        renewExecutor.shutdownNow();
    }

    @Around("@annotation(com.fresh.common.ScheduledLocked)")
    public Object runExclusively(ProceedingJoinPoint pjp) throws Throwable {
        ScheduledLocked locked = resolveAnnotation(pjp);
        if (locked == null || !enabled) {
            return pjp.proceed();
        }
        String key = KEY_PREFIX + (locked.key().isBlank()
                ? pjp.getSignature().toShortString() : locked.key());
        String token = UUID.randomUUID().toString();
        if (!tryLock(key, token, Duration.ofSeconds(locked.ttlSeconds()), locked.fundCritical())) {
            log.debug("定时任务锁被其他实例持有或资金类任务降级跳过，本实例跳过: {}", key);
            return skipValue(pjp);
        }
        Thread taskThread = Thread.currentThread();
        ScheduledFuture<?> renewal = startRenewal(key, token, locked.ttlSeconds(), taskThread);
        try {
            return pjp.proceed();
        } finally {
            if (renewal != null) {
                renewal.cancel(false);
            }
            unlock(key, token);
        }
    }

    /**
     * 执行期间按 TTL/3 续租。
     *
     * <p>修复前：{@code platform-delivery}(TTL 25s)、{@code order-timeout}(TTL 55s) 等任务
     * 单轮执行超过 TTL 时锁会提前过期，另一个实例在下一轮会并发进入同一任务。
     * 续租让「仍在执行」的实例持续持有锁；进程真正崩溃时不再续租，锁最多 TTL 后自动释放。</p>
     */
    private ScheduledFuture<?> startRenewal(String key, String token, long ttlSeconds, Thread taskThread) {
        if (redisTemplate == null || ttlSeconds <= 0) {
            return null;
        }
        long periodMs = Math.max(1000L, ttlSeconds * 1000L / 3);
        AtomicInteger consecutiveFailures = new AtomicInteger();
        return renewExecutor.scheduleAtFixedRate(() -> {
            try {
                Long renewed = redisTemplate.execute(RENEW_SCRIPT, List.of(key), token, String.valueOf(ttlSeconds));
                if (renewed == null || renewed == 0L) {
                    // 锁已丢失：本实例不再是唯一执行者，继续跑会与抢到锁的实例重复扣库存/退款。
                    // 主动中断任务线程，让任务尽快退出而不是无锁跑完。
                    log.warn("定时任务锁已丢失（可能已过期或被删除），中断任务线程: key={}", key);
                    taskThread.interrupt();
                    throw new IllegalStateException("scheduled lock lost");
                }
                consecutiveFailures.set(0);
            } catch (IllegalStateException e) {
                throw e;
            } catch (Exception e) {
                // Redis 短暂不可用：一定次数内保留任务执行并持续尝试续租；持续失败则中断任务，
                // 锁按 TTL 自然释放，避免两个实例都以为自己是唯一执行者。
                if (consecutiveFailures.incrementAndGet() >= 3) {
                    log.error("定时任务锁续租持续失败，中断任务线程: key={}", key, e);
                    taskThread.interrupt();
                    throw new IllegalStateException("scheduled lock renewal disabled", e);
                }
                warnOnce(key, e);
            }
        }, periodMs, periodMs, TimeUnit.MILLISECONDS);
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

    private boolean tryLock(String key, String token, Duration ttl, boolean fundCritical) {
        if (redisTemplate == null) {
            return true;
        }
        try {
            return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(key, token, ttl));
        } catch (Exception e) {
            warnOnce(key, e);
            if (fundCritical) {
                // 资金类任务无法确认互斥：宁可跳过本轮，也不能多实例同时退款/扣库存/打款
                log.error("Redis 不可用，资金类定时任务跳过本轮: key={}", key);
                return false;
            }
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
