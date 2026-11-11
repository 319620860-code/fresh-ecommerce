package com.fresh.task;

import com.fresh.common.ScheduledLocked;
import com.fresh.service.SlaAlertService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * SLA 超时告警定时任务：定期扫描在途超时订单并生成告警（维度2 履约闭环）。
 *
 * <p>间隔由 {@code sla.alert.scan-interval-ms} 配置，默认 5 分钟；首次延迟 30s。</p>
 */
@Component
public class SlaAlertTask {

    private static final Logger log = LoggerFactory.getLogger(SlaAlertTask.class);

    @Autowired
    private SlaAlertService slaAlertService;

    @Scheduled(fixedDelayString = "${sla.alert.scan-interval-ms:300000}", initialDelayString = "30000")
    @ScheduledLocked(key = "sla-alert", ttlSeconds = 240, fundCritical = true)
    public void scan() {
        try {
            int created = slaAlertService.scan();
            if (created > 0) {
                log.info("SLA 超时告警扫描：新增 {} 条", created);
            }
        } catch (Exception e) {
            log.warn("SLA 超时告警扫描失败", e);
        }
    }
}
