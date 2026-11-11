package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.ScheduleZone;
import com.fresh.common.ScheduledLocked;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.User;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 积分到期核销任务（P2-4「会员资产约束半程」）。
 *
 * <p>背景：积分体系原先只有「发放」没有「过期」，等于只奖励不约束，长期会导致
 * 负债无限累积（真实平台普遍设 12 个月有效期）。本任务按流水维度核销：</p>
 *
 * <ul>
 *   <li><b>逐笔核销</b>：只认 EARN 流水的 {@code expire_at}，不按用户总额一刀切——
 *       避免「新积分补旧积分」导致先发后到期的顺序错乱；</li>
 *   <li><b>CAS 幂等闸门</b>：以 {@code expired: 0 → 1} 的原子更新抢占，
 *       定时任务重跑 / 管理端手动触发 / 多实例并发都只会核销一次；</li>
 *   <li><b>不透支</b>：核销量取 {@code min(该笔积分, 当前余额)}，余额已被消费时核销 0，
 *       但仍记一条 EXPIRE 流水留痕（说明该批积分「已花掉后才到期」）；</li>
 *   <li><b>可关闭</b>：{@code member.points.expire-days <= 0} 时不写 expire_at，
 *       任务自然扫不到任何流水，等价永久有效。</li>
 * </ul>
 */
@Component
public class PointsExpireTask {

    private static final Logger log = LoggerFactory.getLogger(PointsExpireTask.class);

    @Autowired
    private PointsLedgerMapper pointsLedgerMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    /** 单轮最多处理条数：避免历史积压时一次扫全表拖慢启动 */
    private static final int BATCH = 500;

    /** 定时调度壳：每 10 分钟一轮，实际逻辑在 {@link #expirePoints()}（管理端手动触发复用） */
    @Scheduled(fixedDelayString = "${member.points.expire-scan-interval-ms:600000}",
            initialDelayString = "90000")
    @ScheduledLocked(key = "points-expire", ttlSeconds = 540, fundCritical = true)
    public void scheduledExpire() {
        expirePoints();
    }

    /**
     * 执行一轮积分到期核销（定时任务与管理端手动触发共用）。
     *
     * @return 本轮核销的积分总数
     */
    public int expirePoints() {
        LocalDateTime now = ScheduleZone.now();
        List<PointsLedger> due = pointsLedgerMapper.selectList(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getChangeType, "EARN")
                .eq(PointsLedger::getExpired, 0)
                .isNotNull(PointsLedger::getExpireAt)
                .le(PointsLedger::getExpireAt, now)
                .orderByAsc(PointsLedger::getExpireAt)
                .last("limit " + BATCH));

        int expiredTotal = 0;
        for (PointsLedger ledger : due) {
            try {
                Integer done = transactionTemplate.execute(status -> expireOne(ledger));
                if (done != null && done > 0) {
                    expiredTotal += done;
                }
            } catch (Exception e) {
                // 单笔失败不影响其余流水，下一轮仍会扫到该笔（CAS 未成功则 expired 仍为 0）
                log.warn("积分到期核销单笔失败，跳过: ledgerId={}, cause={}", ledger.getId(), e.getMessage());
            }
        }
        if (expiredTotal > 0) {
            log.info("本轮积分到期核销完成：{} 笔合计 {} 分", due.size(), expiredTotal);
        }
        return expiredTotal;
    }

    /**
     * 单笔核销（独立事务）：CAS 抢占 → 扣减余额 → 记 EXPIRE 流水 → 站内信提醒。
     *
     * @return 实际扣减的积分（0 表示余额不足或已被并发核销）
     */
    private int expireOne(PointsLedger ledger) {
        // 1. CAS 幂等闸门：仅 expired=0 时置 1，重复执行/并发只成功一次
        int claimed = pointsLedgerMapper.update(null, new LambdaUpdateWrapper<PointsLedger>()
                .eq(PointsLedger::getId, ledger.getId())
                .eq(PointsLedger::getExpired, 0)
                .set(PointsLedger::getExpired, 1));
        if (claimed == 0) {
            return 0;
        }
        User user = userMapper.selectById(ledger.getUserId());
        if (user == null) {
            return 0;
        }
        long balance = user.getPoints() == null ? 0L : user.getPoints();
        int earned = ledger.getPoints() == null ? 0 : ledger.getPoints();
        int deduct = (int) Math.min(earned, Math.max(balance, 0L));
        long newBalance = Math.max(balance - deduct, 0L);
        // 2. 原子扣减（GREATEST 兜底，避免与用户同时消费积分导致负值）
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, user.getId())
                .setSql("points = GREATEST(COALESCE(points, 0) - " + deduct + ", 0)"));

        // 3. 记 EXPIRE 流水（deduct=0 也留痕：该批积分在到期前已被消费）
        PointsLedger ex = new PointsLedger();
        ex.setUserId(user.getId());
        ex.setChangeType("EXPIRE");
        ex.setPoints(deduct);
        ex.setBalance((int) newBalance);
        ex.setBizNo("EXPIRE:" + ledger.getId());
        ex.setRemark("积分到期核销（来源流水 #" + ledger.getId() + "，到期时间 " + ledger.getExpireAt() + "）");
        ex.setExpired(1);
        pointsLedgerMapper.insert(ex);

        // 4. 站内信：让用户知道积分为什么变少（幂等 bizNo）
        if (deduct > 0) {
            notificationService.create(user.getId(), "MEMBER", "积分到期提醒",
                    "您有 " + deduct + " 积分已于 " + ledger.getExpireAt() + " 到期，当前余额 " + newBalance + " 分。",
                    "POINTS_EXPIRE:" + ledger.getId(), "/profile");
            log.info("积分到期核销: userId={}, ledgerId={}, deduct={}, balance={}",
                    user.getId(), ledger.getId(), deduct, newBalance);
        }
        return deduct;
    }
}
