package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.ScheduleZone;
import com.fresh.common.ScheduledLocked;
import com.fresh.entity.User;
import com.fresh.mapper.UserMapper;
import com.fresh.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;

/**
 * 会员日提醒（复购留存抓手 6b）：每周三会员日当天与前一天各推送一次站内信。
 *
 * <p>幂等：bizNo = MEMBER_DAY_REMINDER:{userId}:{会员日日期}:{TODAY|TOMORROW}，
 * 定时任务重跑或多实例并发都不会重复提醒；每用户每天最多一条。</p>
 */
@Component
public class MemberDayReminderTask {

    private static final Logger log = LoggerFactory.getLogger(MemberDayReminderTask.class);
    private static final DayOfWeek MEMBER_DAY = DayOfWeek.WEDNESDAY;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private NotificationService notificationService;

    @Scheduled(cron = "${member.reminder-cron:0 0 9 * * ?}", zone = "Asia/Shanghai")
    @ScheduledLocked(key = "member-day-reminder", ttlSeconds = 300)
    public void scheduledRemind() {
        remind(ScheduleZone.today());
    }

    /** 执行一轮提醒（定时任务与管理端手动触发共用），返回触达用户数 */
    public int remind(LocalDate today) {
        int diff = (MEMBER_DAY.getValue() - today.getDayOfWeek().getValue() + 7) % 7;
        if (diff > 1) {
            return 0;
        }
        LocalDate target = today.plusDays(diff);
        boolean todayIsMemberDay = diff == 0;
        String kind = todayIsMemberDay ? "TODAY" : "TOMORROW";
        String title = todayIsMemberDay ? "今天是会员日，下单积分双倍" : "明天是会员日，提前加购积分双倍";
        String content = todayIsMemberDay
                ? "今天是鲜达会员日（每周三），全场下单积分双倍，成长值照常累计，别错过今天的新鲜。"
                : "明天（" + target + "）是鲜达会员日，下单积分双倍；先把想买的加进购物车，明天结算更划算。";
        String link = todayIsMemberDay ? "/profile" : "/cart";

        List<User> users = userMapper.selectList(new LambdaQueryWrapper<User>()
                .eq(User::getRole, "USER")
                .eq(User::getStatus, 1));
        for (User u : users) {
            try {
                notificationService.create(u.getId(), "MEMBER", title, content,
                        "MEMBER_DAY_REMINDER:" + u.getId() + ":" + target + ":" + kind, link);
            } catch (Exception e) {
                log.warn("会员日提醒单用户失败，继续后续用户: userId={}, cause={}", u.getId(), e.getMessage());
            }
        }
        log.info("会员日提醒已推送: date={}, type={}, users={}", target, kind, users.size());
        return users.size();
    }
}
