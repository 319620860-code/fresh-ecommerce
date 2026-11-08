package com.fresh.task;

import com.fresh.common.ScheduledLocked;
import com.fresh.service.DeliveryCapacityRiskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 运力风险定期复核：每 5 分钟扫描存在活跃半小时达订单的商家。
 *
 * <p>骑手上下线接口与支付后链路已经即时复核；但运维直接改库、补派任务改变运力
 * 等场景没有经过那两个入口，这一轮定期复核保证「承诺 30 分钟却没人送」的订单
 * 最终会被打上标记。只读判定 + 少量标记列更新，不进入任何查询链路。</p>
 */
@Component
public class CapacityRiskScanTask {

    private static final Logger log = LoggerFactory.getLogger(CapacityRiskScanTask.class);

    @Autowired
    private DeliveryCapacityRiskService deliveryCapacityRiskService;

    @Scheduled(fixedDelayString = "${delivery.capacity-risk-scan-interval-ms:300000}",
            initialDelayString = "60000")
    @ScheduledLocked(key = "delivery-capacity-risk", ttlSeconds = 240)
    public void scan() {
        try {
            int risky = deliveryCapacityRiskService.refreshAll();
            if (risky > 0) {
                log.info("运力风险复核: 当前 {} 单承诺半小时达但无可派运力", risky);
            }
        } catch (Exception e) {
            // 单轮失败只记录，下一轮继续复核；不把异常抛给调度线程
            log.warn("运力风险复核失败，下一轮重试: {}", e.getMessage());
        }
    }
}
