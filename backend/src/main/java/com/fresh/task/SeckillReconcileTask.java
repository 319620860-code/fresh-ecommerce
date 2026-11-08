package com.fresh.task;

import com.fresh.common.ScheduledLocked;
import com.fresh.service.SeckillReconcileService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 秒杀库存对账日报（P2）：每日 02:10 跑一轮。
 *
 * <p>排在对账日报的窗口（02:10）而不是数据质量采集（03:40）之前，是为了让平台端
 * 早班第一眼看到的是昨日整日终态；两个任务写不同的 biz_key，互不覆盖。</p>
 */
@Component
public class SeckillReconcileTask {

    @Autowired
    private SeckillReconcileService seckillReconcileService;

    @Scheduled(cron = "${seckill.reconcile.cron:0 10 2 * * ?}", zone = "Asia/Shanghai")
    @ScheduledLocked(key = "seckill-stock-reconcile", ttlSeconds = 300)
    public void daily() {
        seckillReconcileService.run();
    }
}
