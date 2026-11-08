package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.ScheduleZone;
import com.fresh.common.ScheduledLocked;
import com.fresh.entity.MemberLevel;
import com.fresh.entity.User;
import com.fresh.mapper.MemberLevelMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * 会员等级重算任务（P2-4「会员资产约束半程」）。
 *
 * <p>背景：原先等级只在 {@code grantOrderPoints} 里单向升级判定（只升不降），
 * 意味着一旦升到金卡就永久金卡——成长值若因退款扣回、年度清零或运营调账而下降，
 * 权益与身份会长期不匹配。本任务按 {@code member_level.growth_min} 全量重算：
 * 既升级也降级，与升级链路同源（同一张等级表、同一判定规则），不会出现两套口径。</p>
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li><b>只改变化的用户</b>：等级一致时不写库，避免每轮全表 UPDATE；</li>
 *   <li><b>降级才通知</b>：升级由下单即触发（实时），降级是后台动作，用户无感知，
 *       需站内信说明原因（幂等 bizNo 按月去重，避免反复提醒）；</li>
 *   <li><b>可手动触发</b>：管理端 {@code POST /api/admin/member-level/review} 复用同一逻辑，便于演示。</li>
 * </ul>
 */
@Component
public class MemberLevelReviewTask {

    private static final Logger log = LoggerFactory.getLogger(MemberLevelReviewTask.class);

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private MemberLevelMapper memberLevelMapper;

    @Autowired
    private NotificationService notificationService;

    /** 定时调度壳（默认 30 分钟一轮；等级变化是低频事件，无需更密） */
    @Scheduled(fixedDelayString = "${member.level-review-interval-ms:1800000}",
            initialDelayString = "120000")
    @ScheduledLocked(key = "member-level-review", ttlSeconds = 1500)
    public void scheduledReview() {
        reviewLevels();
    }

    /**
     * 执行一轮等级重算（定时任务与管理端手动触发共用）。
     *
     * @return 本轮等级发生变化的用户数
     */
    public int reviewLevels() {
        List<MemberLevel> levels = memberLevelMapper.selectList(
                new LambdaQueryWrapper<MemberLevel>().orderByAsc(MemberLevel::getGrowthMin));
        if (levels.isEmpty()) {
            return 0;
        }
        List<User> users = userMapper.selectList(new LambdaQueryWrapper<User>()
                .eq(User::getRole, "USER")
                .isNotNull(User::getGrowth));
        int changed = 0;
        for (User user : users) {
            try {
            int growth = user.getGrowth() == null ? 0 : user.getGrowth();
            MemberLevel expected = resolveLevel(levels, growth);
            if (expected == null || Objects.equals(expected.getId(), user.getMemberLevelId())) {
                continue;
            }
            Long oldLevelId = user.getMemberLevelId();
            MemberLevel oldLevel = oldLevelId == null ? null : memberLevelMapper.selectById(oldLevelId);
            // CAS：仅当等级仍是读取时的那一档才更新，避免与并发下单升级互相覆盖
            int rows = userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .eq(User::getId, user.getId())
                    .eq(oldLevelId != null, User::getMemberLevelId, oldLevelId)
                    .isNull(oldLevelId == null, User::getMemberLevelId)
                    .set(User::getMemberLevelId, expected.getId()));
            if (rows == 0) {
                continue;
            }
            changed++;
            boolean downgrade = oldLevel != null && expected.getGrowthMin() != null
                    && oldLevel.getGrowthMin() != null
                    && expected.getGrowthMin() < oldLevel.getGrowthMin();
            log.info("会员等级重算: userId={}, {} -> {} (growth={})",
                    user.getId(), oldLevel == null ? "-" : oldLevel.getName(), expected.getName(), growth);
            if (downgrade) {
                // 幂等：同一用户同一目标等级每月最多提醒一次
                String month = ScheduleZone.today().toString().substring(0, 7);
                notificationService.create(user.getId(), "MEMBER", "会员等级调整",
                        "您的会员等级由「" + oldLevel.getName() + "」调整为「" + expected.getName()
                                + "」，当前成长值 " + growth + "。继续下单消费可重新升级。",
                        "LEVEL_DOWN:" + user.getId() + ":" + expected.getId() + ":" + month, "/profile");
            }
            } catch (Exception e) {
                // 单用户异常不中断整轮，下一轮会重新计算
                log.warn("会员等级重算单用户失败，跳过: userId={}, cause={}", user.getId(), e.getMessage());
            }
        }
        if (changed > 0) {
            log.info("本轮会员等级重算完成：{} 位用户等级变化", changed);
        }
        return changed;
    }

    /** 取成长值对应的最高档等级（growth_min <= growth 的最大者） */
    private MemberLevel resolveLevel(List<MemberLevel> levels, int growth) {
        MemberLevel hit = null;
        for (MemberLevel level : levels) {
            int min = level.getGrowthMin() == null ? 0 : level.getGrowthMin();
            if (min <= growth && (hit == null || min > hit.getGrowthMin())) {
                hit = level;
            }
        }
        return hit != null ? hit : levels.get(0);
    }
}
