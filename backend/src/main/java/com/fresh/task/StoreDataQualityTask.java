package com.fresh.task;

import com.fresh.common.ScheduledLocked;
import com.fresh.service.StoreDataQualityService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 门店主数据质量巡检任务：每日一次全量校验门店档案。
 *
 * <p>命中规则写入 {@code store_data_check}；经纬度疑似互换会自动对调并回写。</p>
 */
@Component
public class StoreDataQualityTask {

    @Autowired
    private StoreDataQualityService storeDataQualityService;

    @Scheduled(cron = "${store.data-quality.cron:0 30 3 * * ?}", zone = "Asia/Shanghai")
    @ScheduledLocked(key = "store-data-quality", ttlSeconds = 300)
    public void daily() {
        storeDataQualityService.checkAll();
    }
}
