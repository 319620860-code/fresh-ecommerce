package com.fresh.task;

import com.fresh.common.ScheduledLocked;
import com.fresh.service.DataQualityEventScanService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 数据质量事件采集任务：每日 03:40 跑一轮（排在门店闸门 03:30 之后，先有检查记录再汇总事件）。
 *
 * <p>管理端「立即扫描」走 {@code POST /api/admin/data-quality/scan}，便于演示与验收复跑。</p>
 */
@Component
public class DataQualityEventScanTask {

    @Autowired
    private DataQualityEventScanService scanService;

    @Scheduled(cron = "${data-quality.event-cron:0 40 3 * * ?}", zone = "Asia/Shanghai")
    @ScheduledLocked(key = "data-quality-event", ttlSeconds = 300)
    public void daily() {
        scanService.scanAll();
    }
}
