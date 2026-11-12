package com.fresh.task;

import com.fresh.common.ScheduledLocked;
import com.fresh.service.PaymentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 支付宝待支付单对账任务：与订单超时取消解耦，独立节奏执行。
 *
 * <p>用户付完直接关页面（没回跳、通知也进不来）时，只能靠渠道查询发现这笔钱；
 * 对账本身不做超时取消，取消仍由 {@link OrderTimeoutTask} 负责。方法不加事务，
 * 逐笔确认由确认处理器各自提交，避免长事务拖住连接。</p>
 */
@Component
public class PaymentReconcileTask {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconcileTask.class);

    @Autowired
    private PaymentService paymentService;

    @Scheduled(fixedDelayString = "${payment.reconcile.scan-interval-ms:300000}",
            initialDelayString = "60000")
    @ScheduledLocked(key = "alipay-reconcile", ttlSeconds = 240, fundCritical = true)
    public void reconcile() {
        try {
            Map<String, Object> result = paymentService.reconcilePendingAlipay();
            int settled = ((Number) result.getOrDefault("settled", 0)).intValue();
            if (settled > 0) {
                log.info("支付宝对账入账 {} 笔（本轮查询 {} 笔）",
                        settled, result.getOrDefault("checked", 0));
            }
            Map<String, Object> wx = paymentService.reconcilePendingWechat();
            int wxSettled = ((Number) wx.getOrDefault("settled", 0)).intValue();
            if (wxSettled > 0) {
                log.info("微信对账入账 {} 笔（本轮查询 {} 笔）",
                        wxSettled, wx.getOrDefault("checked", 0));
            }
        } catch (Exception e) {
            // 单轮失败不抛出，下一轮继续；避免异常打断调度线程
            log.warn("支付对账任务失败（下轮重试）: {}", e.getMessage());
        }
    }
}
