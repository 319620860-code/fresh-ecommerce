package com.fresh.task;

import com.fresh.common.ScheduledLocked;
import com.fresh.service.PlatformDeliveryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 平台运力状态流转任务：模拟平台骑手侧的异步回调。
 *
 * <p>真实平台（达达/美团配送）通过 HTTP 回调推送运单状态；演示环境没有真平台，
 * 用定时任务按 {@code delivery.platform-pickup-delay-seconds} 的时间线模拟：
 * 发单后平台骑手到店取货（订单发货），送达后回写运单流水。取货后的运输轨迹
 * 由 {@code LogisticsServiceImpl.autoProgress} 既有任务推进，两段拼成完整履约链。</p>
 */
@Component
public class PlatformDeliveryTask {

    private static final Logger log = LoggerFactory.getLogger(PlatformDeliveryTask.class);

    @Autowired
    private PlatformDeliveryService platformDeliveryService;

    @Scheduled(fixedDelayString = "${delivery.platform-scan-interval-ms:30000}", initialDelayString = "30000")
    @ScheduledLocked(key = "platform-delivery", ttlSeconds = 25)
    public void scheduledAdvance() {
        int advanced = platformDeliveryService.advance();
        if (advanced > 0) {
            log.info("平台运力流转: 本轮取货发货 {} 单", advanced);
        }
    }
}
