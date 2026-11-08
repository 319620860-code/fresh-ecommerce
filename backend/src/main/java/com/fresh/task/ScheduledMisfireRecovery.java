package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.ScheduleZone;
import com.fresh.entity.DataQualityEvent;
import com.fresh.entity.Merchant;
import com.fresh.entity.SeckillActivity;
import com.fresh.mapper.DataQualityEventMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.SeckillActivityMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 每日定时任务的 misfire 补跑。
 *
 * <p>Spring 的 {@code @Scheduled(cron=...)} 在服务停机跨过触发点后不会补跑，
 * 只能等下一个周期（对 02:10 / 03:30 的日任务就是等 24 小时）。
 * 这里在应用就绪后按「今日触发点是否已过 + 今日是否已有完成证据」判断，
 * 只对缺失的日任务补跑一次，且复用任务自身的分布式锁与幂等键：</p>
 *
 * <ul>
 *   <li>秒杀对账：证据是今日已存在 {@code SECKILL_STOCK_DIFF / seckill-reconcile:*} 事件；
 *       没有可对账活动时视为无工作量，不补跑；</li>
 *   <li>门店数据质量：证据是今日触发点之后完成巡检的门店数已覆盖全部门店。</li>
 * </ul>
 *
 * <p>补跑不是「把历史区间重算一遍」：两个任务都是对当前状态出快照，
 * 写入口按 {@code (rule_code,biz_key,event_day)} / {@code (merchant_id,check_code)} 幂等，
 * 重复执行只会覆盖同一条记录，不会产生第二份对账单或重复事件。</p>
 */
@Component
public class ScheduledMisfireRecovery {

    private static final Logger log = LoggerFactory.getLogger(ScheduledMisfireRecovery.class);

    private static final String SECKILL_RULE_CODE = "SECKILL_STOCK_DIFF";
    private static final String SECKILL_BIZ_PREFIX = "seckill-reconcile:";

    @Value("${scheduled.misfire.catchup-enabled:true}")
    private boolean enabled;

    @Value("${scheduled.misfire.first-delay-ms:10000}")
    private long firstDelayMs;

    @Value("${scheduled.misfire.retry-interval-ms:60000}")
    private long retryIntervalMs;

    @Value("${scheduled.misfire.max-attempts:5}")
    private int maxAttempts;

    @Value("${store.data-quality.cron:0 30 3 * * ?}")
    private String storeDataQualityCron;

    @Value("${seckill.reconcile.cron:0 10 2 * * ?}")
    private String seckillReconcileCron;

    @Value("${seckill.reconcile.lookback-days:7}")
    private int seckillLookbackDays;

    @Autowired
    private StoreDataQualityTask storeDataQualityTask;

    @Autowired
    private SeckillReconcileTask seckillReconcileTask;

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private DataQualityEventMapper dataQualityEventMapper;

    @Autowired
    private SeckillActivityMapper seckillActivityMapper;

    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "sched-misfire-recovery");
        thread.setDaemon(true);
        return thread;
    });

    /** 已确认完成（或无需补跑）的任务，后续重试直接跳过，避免每轮重复查库 */
    private final Set<String> settled = ConcurrentHashMap.newKeySet();

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!enabled) {
            return;
        }
        schedule("store-data-quality", storeDataQualityCron, () -> storeDataQualityTask.daily(),
                this::storeQualityDone);
        schedule("seckill-reconcile", seckillReconcileCron, () -> seckillReconcileTask.daily(),
                this::seckillReconcileDone);
    }

    /** 按固定间隔重试若干次：覆盖「崩溃进程的旧锁尚未过期」与「另一实例正在执行」两种情形 */
    private void schedule(String name, String cron, Runnable task, Evidence evidence) {
        int attempts = Math.max(1, maxAttempts);
        for (int i = 0; i < attempts; i++) {
            long delay = firstDelayMs + i * retryIntervalMs;
            executor.schedule(() -> attempt(name, cron, task, evidence), delay, TimeUnit.MILLISECONDS);
        }
    }

    private void attempt(String name, String cron, Runnable task, Evidence evidence) {
        try {
            if (settled.contains(name)) {
                return;
            }
            LocalDateTime trigger = todayTrigger(cron);
            if (trigger == null || ScheduleZone.now().isBefore(trigger)) {
                return;
            }
            if (evidence.satisfied(trigger)) {
                settled.add(name);
                return;
            }
            log.info("定时任务 misfire 补跑: {}（今日触发点 {} 已过且无完成证据）", name, trigger);
            task.run();
            settled.add(name);
        } catch (Exception e) {
            // 锁被其他实例持有 / 临时的 DB 异常：下一次尝试继续
            log.warn("定时任务 misfire 补跑失败，稍后重试: {} cause={}", name, e.getMessage());
        }
    }

    private boolean storeQualityDone(LocalDateTime trigger) {
        long merchants = merchantMapper.selectCount(null);
        if (merchants <= 0) {
            return true;
        }
        long checked = merchantMapper.selectCount(new LambdaQueryWrapper<Merchant>()
                .ge(Merchant::getDataCheckedAt, trigger));
        return checked >= merchants;
    }

    private boolean seckillReconcileDone(LocalDateTime trigger) {
        long events = dataQualityEventMapper.selectCount(new LambdaQueryWrapper<DataQualityEvent>()
                .eq(DataQualityEvent::getRuleCode, SECKILL_RULE_CODE)
                .likeRight(DataQualityEvent::getBizKey, SECKILL_BIZ_PREFIX)
                .eq(DataQualityEvent::getEventDay, ScheduleZone.today()));
        if (events > 0) {
            return true;
        }
        // 没有可对账活动时，跑一轮也不产生事件，视为已完成，避免每次重启都补跑
        LocalDateTime now = ScheduleZone.now();
        long activities = seckillActivityMapper.selectCount(new LambdaQueryWrapper<SeckillActivity>()
                .le(SeckillActivity::getStartTime, now)
                .ge(SeckillActivity::getEndTime, now.minusDays(Math.max(seckillLookbackDays, 1))));
        return activities == 0;
    }

    /** 今日的触发时刻；若不是每天触发或今日无触发点，返回 null */
    private static LocalDateTime todayTrigger(String cron) {
        CronExpression expression = CronExpression.parse(cron);
        LocalDateTime dayStart = ScheduleZone.today().atStartOfDay();
        return expression.next(dayStart.minusNanos(1));
    }

    @FunctionalInterface
    private interface Evidence {
        boolean satisfied(LocalDateTime trigger);
    }
}
