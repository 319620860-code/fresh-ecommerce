package com.fresh.task;

import com.fresh.common.ScheduledLocked;
import com.fresh.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 自有运力自动补派任务（智能调度闭环）。
 *
 * <p>背景：调度引擎（论文 4.4）只在下单瞬间跑一次，自有骑手满载/离线/超半径时订单会
 * 标记「未挂骑手」；此前运力恢复后需要商家手动「重新派单」，对「智能平台」体验是个缺口。</p>
 *
 * <p>本任务每分钟扫描未挂骑手、待支付/待发货的自有渠道订单，自动重跑调度引擎：
 * 运力恢复即自动挂上骑手，商家无需任何操作；商家端「重新派单」保留为急单立即重试入口。
 * 半小时达单若已赶不上 30 分钟硬承诺，claim 的时效门槛自然拒绝，不会硬塞骑手。</p>
 */
@Component
public class SelfDispatchRetryTask {

    private static final Logger log = LoggerFactory.getLogger(SelfDispatchRetryTask.class);

    @Autowired
    private OrderService orderService;

    @Scheduled(fixedDelayString = "${delivery.self-retry-interval-ms:60000}", initialDelayString = "60000")
    @ScheduledLocked(key = "self-dispatch-retry", ttlSeconds = 55)
    public void scheduledRetry() {
        int retried = orderService.autoRetryDispatch();
        if (retried > 0) {
            log.info("自有运力自动补派: 本轮补派 {} 单", retried);
        }
    }
}
