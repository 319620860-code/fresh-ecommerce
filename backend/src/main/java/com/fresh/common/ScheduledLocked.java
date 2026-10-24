package com.fresh.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 定时任务多实例互斥标记：同一 key 在多副本之间只允许一个实例执行。
 *
 * <p>基于 Redis SET NX（带 TTL）实现；Redis 未配置/不可用时自动降级为「每实例各自执行」，
 * 不改变单机部署的既有行为。</p>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ScheduledLocked {

    /** 锁 key（不加前缀），默认取方法签名；不同任务请显式指定，避免类名重构导致重复执行 */
    String key() default "";

    /** 锁自动过期时间（秒）：应略小于任务调度间隔，进程异常退出后可自愈 */
    long ttlSeconds() default 240;
}
