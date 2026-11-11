package com.fresh.task;

import com.fresh.common.ScheduledLocked;
import com.fresh.service.MerchantFundService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 商家提现转账确认与日终对账（提现核心闭环补齐）。
 *
 * <p>确认任务每 5 分钟扫一次 PROCESSING 且 next_retry_at 到期的提现单：
 * 未拿到渠道单号的先幂等重发转账（out_biz_no 不变），再按 order_id/out_biz_no 查单；
 * 只有渠道返回 SUCCESS/FAIL 才迁移状态，查询失败一律退避重试，绝不判失败。
 * 逐单 try/catch 隔离，单笔异常不影响整批。</p>
 *
 * <p>日终对账把近 N 天线上转账单与渠道结果比对：本地 PAID 但渠道 FAIL、
 * 本地 FAILED 但渠道 SUCCESS、受理超 24 小时的单都会给管理员发站内信告警；
 * 可确认的 PROCESSING 单顺带自愈。</p>
 */
@Component
public class MerchantWithdrawalTask {

    private static final Logger log = LoggerFactory.getLogger(MerchantWithdrawalTask.class);

    @Autowired
    private MerchantFundService merchantFundService;

    @Value("${withdraw.confirm-batch-size:50}")
    private int batchSize;

    @Value("${withdraw.reconcile-days:7}")
    private int reconcileDays;

    /** 受理中转账结果确认：5 分钟一轮，单批默认 50 单。 */
    @Scheduled(fixedDelayString = "${withdraw.confirm-scan-interval-ms:300000}",
            initialDelayString = "60000")
    @ScheduledLocked(key = "merchant-withdraw-confirm", ttlSeconds = 240, fundCritical = true)
    public void confirmPendingTransfers() {
        try {
            int processed = merchantFundService.confirmProcessingWithdrawals(batchSize);
            if (processed > 0) {
                log.info("提现转账确认任务处理 {} 单", processed);
            }
        } catch (Exception e) {
            log.error("提现转账确认任务异常：{}", e.getMessage(), e);
        }
    }

    /** 日终对账：默认每天 02:30，回看近 7 天线上转账提现单。 */
    @Scheduled(cron = "${withdraw.reconcile-cron:0 30 2 * * *}", zone = "Asia/Shanghai")
    @ScheduledLocked(key = "merchant-withdraw-reconcile", ttlSeconds = 300)
    public void reconcileWithdrawals() {
        try {
            int diff = merchantFundService.reconcileWithdrawals(reconcileDays);
            log.info("提现日终对账完成，差异/自愈 {} 条", diff);
        } catch (Exception e) {
            log.error("提现日终对账任务异常：{}", e.getMessage(), e);
        }
    }
}
