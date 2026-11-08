package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.ScheduleZone;
import com.fresh.common.ScheduledLocked;
import com.fresh.common.SupplierQualification;
import com.fresh.entity.Merchant;
import com.fresh.entity.Supplier;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.SupplierMapper;
import com.fresh.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * 供应商资质巡检任务：
 * 定时重算资质状态（到期后自动置为 EXPIRED），并在到期前 N 天/已过期时给商家发站内信。
 * bizNo 携带供应商 id + 证件到期日——同一证件的提醒天然幂等，换证后到期日变化会重新提醒。
 */
@Component
public class SupplierQualificationTask {

    private static final Logger log = LoggerFactory.getLogger(SupplierQualificationTask.class);

    @Autowired
    private SupplierMapper supplierMapper;

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private NotificationService notificationService;

    /** 到期前多少天开始提醒 */
    @Value("${supplier.qualification.expiring-days:30}")
    private int expiringDays;

    /** 扫描间隔（毫秒），默认 6 小时 */
    @Value("${supplier.qualification.scan-interval-ms:21600000}")
    private long scanIntervalMs;

    @Scheduled(fixedDelayString = "${supplier.qualification.scan-interval-ms:21600000}")
    @ScheduledLocked(key = "supplier-qualification", ttlSeconds = 3600)
    public void scan() {
        runOnce();
    }

    /**
     * 跑一轮巡检，返回本轮发出提醒的供应商家数。
     * 巡检默认 6 小时一轮，演示与 e2e 不可能等窗口，故由管理端触发接口调用本方法。
     */
    public int runOnce() {
        LocalDate today = ScheduleZone.today();
        int expired = 0;
        int expiring = 0;
        for (Supplier s : supplierMapper.selectList(new LambdaQueryWrapper<>())) {
            try {
                int notice = checkOne(s, today);
                if (notice == EXPIRED_NOTICE) {
                    expired++;
                } else if (notice == EXPIRING_NOTICE) {
                    expiring++;
                }
            } catch (Exception e) {
                // 单家供应商异常不中断整轮，下一轮会重新扫描
                log.warn("供应商资质巡检单家失败，跳过: supplierId={}, cause={}", s.getId(), e.getMessage());
            }
        }
        if (expired > 0 || expiring > 0) {
            log.info("供应商资质巡检完成: 已过期 {} 家, 即将到期 {} 家", expired, expiring);
        }
        return expired + expiring;
    }

    /** 无到期日 / 无需提醒 */
    public static final int NO_NOTICE = 0;
    /** 已发「已过期」提醒 */
    public static final int EXPIRED_NOTICE = 1;
    /** 已发「即将到期」提醒 */
    public static final int EXPIRING_NOTICE = 2;

    /**
     * 复核单家供应商：到期状态回写 + 按需提醒（bizNo 幂等，换证后到期日变化会重新提醒）。
     *
     * <p>定时巡检间隔是 6 小时，而资质由商家自己录入/更新，等到下一轮巡检才提醒等于当天看不见风险；
     * 因此新建与换证后立即调用本方法，巡检仅兜住「时间自然推进导致的到期」。</p>
     */
    public int checkOne(Supplier s, LocalDate today) {
        String status = SupplierQualification.statusOf(s, today);
        if (!status.equals(s.getQualificationStatus())) {
            Supplier patch = new Supplier();
            patch.setId(s.getId());
            patch.setQualificationStatus(status);
            supplierMapper.updateById(patch);
        }
        LocalDate expiry = SupplierQualification.earliestExpiry(s);
        if (expiry == null) {
            return NO_NOTICE;
        }
        Merchant m = merchantMapper.selectById(s.getMerchantId());
        Long merchantUserId = m == null ? null : m.getUserId();
        if (merchantUserId == null) {
            return NO_NOTICE;
        }
        if (SupplierQualification.hasExpired(s, today)) {
            notificationService.create(merchantUserId, "SUPPLIER", "供应商资质已过期",
                    "供应商「" + s.getName() + "」的资质已于 " + expiry
                            + " 到期，采购入库已被系统拦截；请尽快更新资质后恢复进货。",
                    "SUPPLIER_QUAL:EXPIRED:" + s.getId() + ":" + expiry, "/merchant/suppliers");
            return EXPIRED_NOTICE;
        }
        if (!expiry.isAfter(today.plusDays(expiringDays))) {
            long daysLeft = ChronoUnit.DAYS.between(today, expiry);
            notificationService.create(merchantUserId, "SUPPLIER", "供应商资质即将到期",
                    "供应商「" + s.getName() + "」的资质将于 " + expiry + " 到期（剩余 "
                            + daysLeft + " 天），请提前更新，避免影响采购入库。",
                    "SUPPLIER_QUAL:EXPIRING:" + s.getId() + ":" + expiry, "/merchant/suppliers");
            return EXPIRING_NOTICE;
        }
        return NO_NOTICE;
    }
}
