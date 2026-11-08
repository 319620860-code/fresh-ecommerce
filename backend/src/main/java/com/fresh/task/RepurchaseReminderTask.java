package com.fresh.task;

import com.fresh.common.ScheduledLocked;
import com.fresh.service.RepurchaseReminderService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * P0-2 主动复购/补货提醒任务：每天 09:30 扫描一次（对齐 MemberDayReminderTask  morning push 时段）。
 *
 * <p>多实例安全：@ScheduledLocked 分布式锁兜底，锁内唯一实例执行；
 * bizNo {@code REPLENISH:userId:categoryId:yyyyMMdd} 保证同用户同品类同天只推一次。</p>
 */
@Slf4j
@Component
public class RepurchaseReminderTask {

    @Autowired
    private RepurchaseReminderService repurchaseReminderService;

    @Scheduled(cron = "${repurchase.reminder-cron:0 30 9 * * ?}", zone = "Asia/Shanghai")
    @ScheduledLocked(key = "repurchase-reminder", ttlSeconds = 300)
    public void scan() {
        try {
            int touched = repurchaseReminderService.scan();
            if (touched > 0) {
                log.info("[复购提醒] 本轮触达 {} 位用户", touched);
            }
        } catch (Exception e) {
            // 定时任务吞异常：单轮失败不影响下一次调度
            log.warn("[复购提醒] 扫描失败: {}", e.getMessage());
        }
    }
}
