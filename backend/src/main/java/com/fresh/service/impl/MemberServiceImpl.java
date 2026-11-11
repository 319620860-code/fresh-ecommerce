package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.common.MemberLevelRule;
import com.fresh.dto.MemberInfoVO;
import com.fresh.dto.MyRepurchaseVO;
import com.fresh.dto.RepurchaseCompareVO;
import com.fresh.entity.MemberLevel;
import com.fresh.entity.Order;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.User;
import com.fresh.mapper.MemberLevelMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.MemberService;
import com.fresh.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

/**
 * 会员与积分服务实现。
 */
@Service
public class MemberServiceImpl implements MemberService {

    @Autowired
    private UserMapper userMapper;
    @Autowired
    private MemberLevelMapper memberLevelMapper;
    @Autowired
    private PointsLedgerMapper pointsLedgerMapper;

    @Autowired
    private com.fresh.mapper.OrderMapper orderMapper;
    @Autowired
    private NotificationService notificationService;

    /** 积分有效期（天）：0 或负数表示永久有效（P2-4 会员资产约束半程） */
    @Value("${member.points.expire-days:365}")
    private int pointsExpireDays;

    @Override
    public MemberInfoVO getMemberInfo(Long userId) {
        User u = userMapper.selectById(userId);
        if (u == null) {
            throw new BizException("用户不存在");
        }
        Long levelId = MemberLevelRule.effectiveLevelId(u);
        MemberLevel level = memberLevelMapper.selectById(levelId);
        if (level == null) {
            level = memberLevelMapper.selectOne(new LambdaQueryWrapper<MemberLevel>()
                    .eq(MemberLevel::getLevel, 1).last("limit 1"));
        }
        MemberLevel next = memberLevelMapper.selectOne(new LambdaQueryWrapper<MemberLevel>()
                .gt(MemberLevel::getGrowthMin, level.getGrowthMin())
                .orderByAsc(MemberLevel::getGrowthMin).last("limit 1"));

        int growth = u.getGrowth() == null ? 0 : u.getGrowth();
        MemberInfoVO vo = new MemberInfoVO();
        vo.setUserId(u.getId());
        vo.setNickname(u.getNickname());
        vo.setPoints(u.getPoints() == null ? 0L : u.getPoints());
        vo.setGrowth(growth);
        vo.setMemberLevelId(levelId);
        vo.setLevelName(level == null ? "普通会员" : level.getName());
        vo.setDiscountRate(level == null || level.getDiscountRate() == null ? BigDecimal.ONE : level.getDiscountRate());
        vo.setPointsRate(level == null || level.getPointsRate() == null ? BigDecimal.ONE : level.getPointsRate());
        if (next != null) {
            vo.setNextLevelName(next.getName());
            vo.setNextDiscountRate(next.getDiscountRate());
            vo.setNextPointsRate(next.getPointsRate());
            vo.setNextGrowthMin(next.getGrowthMin());
            vo.setGapToNext(Math.max(0, next.getGrowthMin() - growth));
        }
        // D5 权益透明「已省金额一页清」：历史订单的会员折扣 + 优惠券抵扣聚合
        fillSaved(vo, userId);
        fillMemberDay(vo);
        try {
            RepurchaseCompareVO compare = repurchaseCompare(90);
            vo.setRepurchaseCompare(compare);
            vo.setMyRepurchase(myRepurchase(userId, 90, compare));
        } catch (Exception ignored) {
            // 统计异常不影响会员卡主流程
        }
        return vo;
    }

    @Override
    public Map<String, Object> pointsLedger(Long userId, int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(50, Math.max(1, size));
        Page<PointsLedger> result = pointsLedgerMapper.selectPage(new Page<>(p, s),
                new LambdaQueryWrapper<PointsLedger>()
                        .eq(PointsLedger::getUserId, userId)
                        .orderByDesc(PointsLedger::getCreatedAt)
                        .orderByDesc(PointsLedger::getId));
        List<Map<String, Object>> records = new ArrayList<>();
        for (PointsLedger l : result.getRecords()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", l.getId());
            row.put("changeType", l.getChangeType());
            row.put("changeTypeText", ledgerTypeText(l.getChangeType()));
            row.put("points", l.getPoints());
            row.put("balance", l.getBalance());
            row.put("remark", l.getRemark());
            row.put("expireAt", l.getExpireAt() == null ? null : l.getExpireAt().toString());
            row.put("expired", l.getExpired());
            row.put("createdAt", l.getCreatedAt() == null ? null : l.getCreatedAt().toString());
            records.add(row);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("records", records);
        data.put("total", result.getTotal());
        data.put("page", p);
        data.put("size", s);
        return data;
    }

    private static final int CHECKIN_POINTS = 5;

    @Override
    public Map<String, Object> checkinStatus(Long userId) {
        User u = userMapper.selectById(userId);
        if (u == null) {
            throw new BizException("用户不存在");
        }
        LocalDate today = LocalDate.now();
        String todayBiz = "CHECKIN:" + userId + ":" + today;
        boolean checkedToday = pointsLedgerMapper.selectCount(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getUserId, userId)
                .eq(PointsLedger::getBizNo, todayBiz)) > 0;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("checkedToday", checkedToday);
        data.put("streak", streakOf(userId, today));
        data.put("points", u.getPoints() == null ? 0 : u.getPoints());
        data.put("todayPoints", CHECKIN_POINTS);
        return data;
    }

    @Override
    @Transactional
    public Map<String, Object> checkin(Long userId) {
        User u = userMapper.selectById(userId);
        if (u == null) {
            throw new BizException("用户不存在");
        }
        LocalDate today = LocalDate.now();
        String bizNo = "CHECKIN:" + userId + ":" + today;
        if (pointsLedgerMapper.selectCount(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getUserId, userId).eq(PointsLedger::getBizNo, bizNo)) > 0) {
            throw new BizException("今天已经签过到了，明天再来");
        }
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, userId)
                .setSql("points = COALESCE(points,0) + " + CHECKIN_POINTS));
        User after = userMapper.selectById(userId);
        int streak = streakOf(userId, today) + 1;

        PointsLedger ledger = new PointsLedger();
        ledger.setUserId(userId);
        ledger.setChangeType("EARN");
        ledger.setPoints(CHECKIN_POINTS);
        ledger.setBalance((int) (long) after.getPoints());
        ledger.setBizNo(bizNo);
        ledger.setRemark("每日签到（连签 " + streak + " 天）");
        ledger.setExpired(0);
        ledger.setExpireAt(LocalDateTime.now().plusDays(pointsExpireDays > 0 ? pointsExpireDays : 365));
        try {
            pointsLedgerMapper.insert(ledger);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 并发双领兜底：唯一键（biz_no）命中 → 事务回滚积分增量，按「已签到」返回
            throw new BizException("今天已经签过到了，明天再来");
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("checkedToday", true);
        data.put("awarded", CHECKIN_POINTS);
        data.put("streak", streak);
        data.put("points", after.getPoints());
        return data;
    }

    /** 连签天数：从「今天（已签）」或「昨天」起向前连续计数 */
    private int streakOf(Long userId, LocalDate today) {
        String todayBiz = "CHECKIN:" + userId + ":" + today;
        boolean checkedToday = pointsLedgerMapper.selectCount(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getUserId, userId).eq(PointsLedger::getBizNo, todayBiz)) > 0;
        LocalDate cursor = checkedToday ? today : today.minusDays(1);
        int streak = 0;
        while (streak < 3650) {
            String biz = "CHECKIN:" + userId + ":" + cursor;
            if (pointsLedgerMapper.selectCount(new LambdaQueryWrapper<PointsLedger>()
                    .eq(PointsLedger::getUserId, userId).eq(PointsLedger::getBizNo, biz)) == 0) {
                break;
            }
            streak += 1;
            cursor = cursor.minusDays(1);
        }
        return streak;
    }

    @Override
    public Map<String, Object> memberCard(Long userId) {
        User u = userMapper.selectById(userId);
        if (u == null) {
            throw new BizException("用户不存在");
        }
        Long levelId = MemberLevelRule.effectiveLevelId(u);
        MemberLevel level = memberLevelMapper.selectById(levelId);
        if (level == null) {
            level = memberLevelMapper.selectOne(new LambdaQueryWrapper<MemberLevel>()
                    .eq(MemberLevel::getLevel, 1).last("limit 1"));
        }
        String memberNo = luhnNumber(69L * 100000000L + (userId % 100000000L), 11);
        LocalDate since = u.getCreatedAt() == null ? LocalDate.now() : u.getCreatedAt().toLocalDate();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("memberNo", memberNo);
        data.put("barcode", memberNo);
        data.put("levelName", level == null ? "普通会员" : level.getName());
        data.put("discountRate", level == null || level.getDiscountRate() == null ? BigDecimal.ONE : level.getDiscountRate());
        data.put("pointsRate", level == null || level.getPointsRate() == null ? BigDecimal.ONE : level.getPointsRate());
        data.put("growth", u.getGrowth() == null ? 0 : u.getGrowth());
        data.put("points", u.getPoints() == null ? 0 : u.getPoints());
        data.put("memberSince", since.toString());
        // 付费会员（卡密激活）显示真实到期日；成长值会员沿用注册日起一年的电子卡口径
        java.time.LocalDateTime expireAt = MemberLevelRule.displayExpireAt(u, since.plusYears(1).atStartOfDay());
        data.put("validUntil", expireAt == null ? since.plusYears(1).toString() : expireAt.toLocalDate().toString());
        data.put("paidMember", MemberLevelRule.paidActive(u));
        data.put("memberExpireAt", MemberLevelRule.paidActive(u) ? u.getMemberExpireAt() : null);
        data.put("status", "ACTIVE");
        data.put("statusText", "会籍有效");
        return data;
    }

    /** 按 Luhn 算法给数字串补校验位（右侧起隔位翻倍），返回总长 digits 位 */
    private static String luhnNumber(long prefix, int digits) {
        String base = String.valueOf(prefix);
        if (base.length() > digits - 1) {
            base = base.substring(base.length() - (digits - 1));
        }
        while (base.length() < digits - 1) {
            base = "0" + base;
        }
        int sum = 0;
        boolean dbl = true;
        for (int i = base.length() - 1; i >= 0; i--) {
            int d = base.charAt(i) - '0';
            if (dbl) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            dbl = !dbl;
        }
        int check = (10 - sum % 10) % 10;
        return base + check;
    }

    private static String ledgerTypeText(String type) {
        if (type == null) {
            return "积分变动";
        }
        switch (type) {
            case "EARN":
                return "消费得积分";
            case "SPEND":
                return "积分抵扣";
            case "REFUND":
                return "退款退还积分";
            case "EXPIRE":
                return "积分过期";
            case "DEDUCT":
                return "积分扣回";
            case "REVOKE":
                return "绿色积分回收";
            default:
                return "积分变动";
        }
    }

    /** 会员日规则：每周三（复购留存抓手 6b） */
    private static final DayOfWeek MEMBER_DAY = DayOfWeek.WEDNESDAY;

    /** 今天是否会员日 */
    public static boolean isMemberDay(LocalDate date) {
        return date != null && date.getDayOfWeek() == MEMBER_DAY;
    }

    /** 距 date 最近的会员日（含当天） */
    private static LocalDate nextMemberDay(LocalDate date) {
        int diff = (MEMBER_DAY.getValue() - date.getDayOfWeek().getValue() + 7) % 7;
        return date.plusDays(diff);
    }

    /** 填充会员日字段：规则 / 今天是否会员日 / 下一个会员日 / 权益文案 */
    private void fillMemberDay(MemberInfoVO vo) {
        LocalDate today = LocalDate.now();
        LocalDate next = nextMemberDay(today);
        vo.setMemberDayLabel("每周三");
        vo.setIsMemberDay(isMemberDay(today));
        vo.setNextMemberDate(next.toString());
        vo.setDaysToMemberDay((int) ChronoUnit.DAYS.between(today, next));
        vo.setMemberDayBenefit("会员日下单积分双倍");
    }

    /** 个人复购次数：窗口内已支付订单数 − 1（首单不算复购） */
    private MyRepurchaseVO myRepurchase(Long userId, int windowDays, RepurchaseCompareVO compare) {
        long paid = orderMapper.selectCount(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .isNotNull(Order::getPayTime)
                .ge(Order::getPayTime, LocalDateTime.now().minusDays(windowDays)));
        long sample = compare.getSampleSize() == null ? 0L : compare.getSampleSize();
        MyRepurchaseVO vo = new MyRepurchaseVO();
        vo.setWindowDays(windowDays);
        vo.setCount(Math.max(0L, paid - 1));
        vo.setMemberAvg(compare.getMemberAvgRepurchase());
        vo.setSampleSize(sample);
        vo.setMinSampleSize(compare.getMinSampleSize());
        vo.setShowPlatformAvg(sample >= compare.getMinSampleSize());
        return vo;
    }

    @Override
    public RepurchaseCompareVO repurchaseCompare(int windowDays) {
        RepurchaseCompareVO vo = new RepurchaseCompareVO();
        // 对抗加固：窗口天数钳制在 1~3650，防超大值 minusDays 溢出 MySQL DATETIME 范围致查询异常
        windowDays = Math.max(1, Math.min(windowDays, 3650));
        vo.setWindowDays(windowDays);
        LocalDateTime from = LocalDateTime.now().minusDays(windowDays);
        // 窗口内有支付的用户 → 订单数聚合
        List<Order> orders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .isNotNull(Order::getPayTime)
                .ge(Order::getPayTime, from));
        Map<Long, Integer> orderCountByUser = new HashMap<>();
        for (Order o : orders) {
            if (o.getUserId() != null) {
                orderCountByUser.merge(o.getUserId(), 1, Integer::sum);
            }
        }
        if (orderCountByUser.isEmpty()) {
            vo.setMemberMonthlyRepurchase(0.0);
            vo.setNormalMonthlyRepurchase(0.0);
            vo.setRatio(0.0);
            vo.setMemberUsers(0L);
            vo.setNormalUsers(0L);
            vo.setMemberAvgRepurchase(0.0);
            vo.setMemberRepurchaseRate(0.0);
            vo.setNormalRepurchaseRate(0.0);
            vo.setMemberRepeatBuyers(0L);
            vo.setNormalRepeatBuyers(0L);
            vo.setSampleSize(0L);
            vo.setLabel("统计窗口内暂无支付订单");
            return vo;
        }
        // 用户分层：生效等级 > 1 视为付费会员（成长值等级与卡密激活等级同口径）
        Map<Long, Integer> levelByUser = new HashMap<>();
        for (User u : userMapper.selectBatchIds(orderCountByUser.keySet())) {
            levelByUser.put(u.getId(), (int) (long) MemberLevelRule.effectiveLevelId(u));
        }
        long memberRepurchase = 0;
        long memberUsers = 0;
        long memberRepeatBuyers = 0;
        long normalRepurchase = 0;
        long normalUsers = 0;
        long normalRepeatBuyers = 0;
        for (Map.Entry<Long, Integer> e : orderCountByUser.entrySet()) {
            int repurchase = Math.max(0, e.getValue() - 1); // 首单不算复购
            boolean repeat = e.getValue() >= 2;
            boolean isMember = levelByUser.getOrDefault(e.getKey(), 1) > 1;
            if (isMember) {
                memberRepurchase += repurchase;
                memberUsers++;
                if (repeat) {
                    memberRepeatBuyers++;
                }
            } else {
                normalRepurchase += repurchase;
                normalUsers++;
                if (repeat) {
                    normalRepeatBuyers++;
                }
            }
        }
        double months = Math.max(1, windowDays) / 30.0;
        double memberAvg = memberUsers == 0 ? 0.0
                : round1(memberRepurchase / (double) memberUsers / months);
        double normalAvg = normalUsers == 0 ? 0.0
                : round1(normalRepurchase / (double) normalUsers / months);
        vo.setMemberMonthlyRepurchase(memberAvg);
        vo.setNormalMonthlyRepurchase(normalAvg);
        vo.setMemberUsers(memberUsers);
        vo.setNormalUsers(normalUsers);
        vo.setMemberAvgRepurchase(memberUsers == 0 ? 0.0 : round1(memberRepurchase / (double) memberUsers));
        vo.setMemberRepurchaseRate(memberUsers == 0 ? 0.0 : round1(memberRepeatBuyers * 100.0 / memberUsers));
        vo.setNormalRepurchaseRate(normalUsers == 0 ? 0.0 : round1(normalRepeatBuyers * 100.0 / normalUsers));
        vo.setMemberRepeatBuyers(memberRepeatBuyers);
        vo.setNormalRepeatBuyers(normalRepeatBuyers);
        vo.setSampleSize(memberUsers);
        vo.setMinSampleSize(5);
        vo.setRatio(normalAvg <= 0 ? null : round1(memberAvg / normalAvg));
        if (memberUsers == 0 || normalUsers == 0) {
            vo.setLabel(String.format("会员月均复购 %.1f 次（普通用户样本不足）", memberAvg));
        } else {
            vo.setLabel(String.format("会员月均复购 %.1f 次，是普通用户（%.1f 次）的 %.1f 倍",
                    memberAvg, normalAvg, vo.getRatio() == null ? 0.0 : vo.getRatio()));
        }
        return vo;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    /** 聚合「已省金额」：全量（会员折扣+券抵扣）与本年度口径，无记录时为 0 */
    private void fillSaved(MemberInfoVO vo, Long userId) {
        try {
            java.util.List<com.fresh.entity.Order> orders = orderMapper.selectList(
                    new LambdaQueryWrapper<com.fresh.entity.Order>()
                            .eq(com.fresh.entity.Order::getUserId, userId)
                            .ne(com.fresh.entity.Order::getStatus, "CANCELLED"));
            java.math.BigDecimal total = java.math.BigDecimal.ZERO;
            java.math.BigDecimal year = java.math.BigDecimal.ZERO;
            long savedOrders = 0;
            int yearStart = java.time.LocalDate.now().getYear();
            for (com.fresh.entity.Order o : orders) {
                java.math.BigDecimal saved = nz(o.getMemberDiscount()).add(nz(o.getCouponDiscount()));
                if (saved.signum() > 0) {
                    savedOrders++;
                    total = total.add(saved);
                    if (o.getCreatedAt() != null && o.getCreatedAt().getYear() == yearStart) {
                        year = year.add(saved);
                    }
                }
            }
            vo.setTotalSaved(total.setScale(2, java.math.RoundingMode.HALF_UP));
            vo.setSavedThisYear(year.setScale(2, java.math.RoundingMode.HALF_UP));
            vo.setSavedOrderCount(savedOrders);
        } catch (Exception ignored) {
            // 聚合失败不阻断会员中心：金额留空由前端隐藏展示
        }
    }

    private static java.math.BigDecimal nz(java.math.BigDecimal v) {
        return v == null ? java.math.BigDecimal.ZERO : v;
    }

    @Override
    public BigDecimal getDiscountRate(Long userId) {
        User u = userMapper.selectById(userId);
        Long levelId = MemberLevelRule.effectiveLevelId(u);
        if (u == null || levelId == null) {
            return BigDecimal.ONE;
        }
        MemberLevel level = memberLevelMapper.selectById(levelId);
        if (level == null || level.getDiscountRate() == null) {
            return BigDecimal.ONE;
        }
        return level.getDiscountRate();
    }

    @Override
    @Transactional
    public void grantOrderPoints(Order order) {
        if (order == null || order.getUserId() == null) {
            return;
        }
        // 幂等：同一订单已发过积分则跳过
        Long existed = pointsLedgerMapper.selectCount(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getBizNo, "EARN:" + order.getOrderNo())
                .eq(PointsLedger::getChangeType, "EARN"));
        if (existed != null && existed > 0) {
            return;
        }
        User u = userMapper.selectById(order.getUserId());
        if (u == null) {
            return;
        }
        // 生效等级（付费会员优先），与折扣/领券同口径：卡密激活的金卡会员若按成长值等级算，
        // 会拿 1.0 倍率入账，权益在下单返积分这一环静默失效。
        MemberLevel level = memberLevelMapper.selectById(MemberLevelRule.effectiveLevelId(u));
        BigDecimal rate = level != null && level.getPointsRate() != null ? level.getPointsRate() : BigDecimal.ONE;
        // 实付金额（含运费）按倍率转积分，向下取整
        BigDecimal base = order.getPayAmount() == null ? BigDecimal.ZERO : order.getPayAmount();
        int earned = base.multiply(rate).setScale(0, RoundingMode.DOWN).intValue();
        // 6b 会员日（每周三）：下单积分双倍（成长值不翻倍）；幂等口径不变（bizNo 仍为 EARN:orderNo）
        boolean memberDay = isMemberDay(LocalDate.now());
        if (memberDay && earned > 0) {
            earned = earned * 2;
        }
        if (earned <= 0) {
            return;
        }
        int growthAdd = base.setScale(0, RoundingMode.DOWN).intValue();
        // R-03：积分/成长值改为原子累加（DB 侧 points = points + N），消除并发下单的丢失更新；
        // 不再读取快照后 updateById 整行回写（旧实现会丢失并发的另一笔积分变更）。
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, u.getId())
                .setSql("points = COALESCE(points,0) + " + earned
                        + ", growth = COALESCE(growth,0) + " + growthAdd));
        // 重新读取最新值用于登记流水与等级重算（避免基于陈旧快照计算）
        User after = userMapper.selectById(u.getId());
        int newGrowth = after.getGrowth() == null ? 0 : after.getGrowth();
        // 升级判定：成长值达到更高等级门槛则提升（升级发站内信告知新权益，降级由重算任务处理）
        // R-14 口径：此处 up 只会 ≥ 当前档（正常消费成长值只增不减），本方法不会主动降级；
        // 仅管理端调账可能把成长值改低 → 由等级重算任务统一降级并必发通知（与其口径一致），
        // 消费路径无需在此重复降级通知逻辑。
        int prevLevelId = after.getMemberLevelId() == null ? 1 : (int) (long) after.getMemberLevelId();
        MemberLevel up = memberLevelMapper.selectOne(new LambdaQueryWrapper<MemberLevel>()
                .le(MemberLevel::getGrowthMin, newGrowth)
                .orderByDesc(MemberLevel::getGrowthMin).last("limit 1"));
        if (up != null && up.getId() > prevLevelId) {
            // 仅更新等级列，避免整行回写覆盖并发的积分/成长值变更（R-03）
            userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .eq(User::getId, u.getId())
                    .set(User::getMemberLevelId, up.getId()));
            notificationService.create(after.getId(), "MEMBER", "会员升级啦",
                    "恭喜！您已升级为" + up.getName() + "，全场商品享 "
                            + up.getDiscountRate().multiply(new BigDecimal(10)).stripTrailingZeros().toPlainString()
                            + " 折会员价、积分 " + up.getPointsRate().stripTrailingZeros().toPlainString()
                            + " 倍，快去逛逛吧",
                    "MEMBER_UP:" + after.getId() + ":" + up.getId(), "/profile");
        }

        PointsLedger ledger = new PointsLedger();
        ledger.setUserId(after.getId());
        ledger.setChangeType("EARN");
        ledger.setPoints(earned);
        ledger.setBalance((int) (long) after.getPoints());
        ledger.setBizNo("EARN:" + order.getOrderNo());
        ledger.setRemark(memberDay ? "订单消费得积分（会员日双倍）" : "订单消费得积分");
        // P2-4：发放即定有效期（默认 365 天），到期由 PointsExpireTask 核销；
        // <=0 视为永久有效（保留「永不过期」配置能力）。
        ledger.setExpired(0);
        if (pointsExpireDays > 0) {
            ledger.setExpireAt(LocalDateTime.now().plusDays(pointsExpireDays));
        }
        pointsLedgerMapper.insert(ledger);
    }

    @Override
    @Transactional
    public void spendPoints(Long userId, int points, String orderNo) {
        if (points <= 0) {
            return;
        }
        // R-03：原子扣减并校验余额（WHERE points >= #{points}）。
        // 旧实现读取快照后 updateById，并发两单各扣 100 而实有 100 时会被「静默夹 0」导致积分超花；
        // 现改为 DB 侧原子扣减，余额不足时影响行数=0 → 抛异常，杜绝超花。
        int rows = userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, userId)
                .ge(User::getPoints, points)
                .setSql("points = COALESCE(points,0) - " + points));
        if (rows == 0) {
            throw new BizException("积分余额不足，无法用积分抵扣");
        }
        User after = userMapper.selectById(userId);

        PointsLedger ledger = new PointsLedger();
        ledger.setUserId(userId);
        ledger.setChangeType("SPEND");
        ledger.setPoints(points);
        ledger.setBalance((int) (long) after.getPoints());
        ledger.setBizNo("SPEND:" + orderNo);
        ledger.setRemark("积分抵扣现金");
        pointsLedgerMapper.insert(ledger);
    }

    /**
     * 取消订单时退还已抵扣的积分（增量语义，见 {@link #refundPoints(Long, int, String, String)}）。
     */
    @Override
    @Transactional
    public void refundPoints(Long userId, int points, String orderNo) {
        refundPoints(userId, points, orderNo, null);
    }

    /**
     * 退还订单抵扣的积分（R-01 增量核算）。
     *
     * <p>同一订单可能先经过多次部分退款（每次按比例退还一部分），最终再退剩余——
     * 本方法以「该订单全部 REFUND 流水合计」为已退基线，只补退差额：
     * 多次退款累计恰好等于全额退一次，既不会少退（旧实现按 bizNo 精确幂等，
     * 部分退款后的第二次调用被静默拦截，用户白白损失剩余抵扣积分），也不会多退。</p>
     *
     * <p>幂等：基线已 ≥ 目标额时直接返回；重复执行同一退款不会重复加回。</p>
     *
     * @param idemSuffix 非空时作为 bizNo 后缀区分同一订单的多次退款流水（传退款单号）；
     *                   首次退还用无后缀的 {@code REFUND:orderNo}，保持历史口径
     */
    @Override
    @Transactional
    public void refundPoints(Long userId, int points, String orderNo, String idemSuffix) {
        if (points <= 0 || userId == null || orderNo == null) {
            return;
        }
        // 已退基线：该订单名下的全部 REFUND 流水（REFUND:orderNo 或 REFUND:orderNo:后缀）
        List<PointsLedger> prior = pointsLedgerMapper.selectList(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getUserId, userId)
                .eq(PointsLedger::getChangeType, "REFUND")
                .and(w -> w.eq(PointsLedger::getBizNo, "REFUND:" + orderNo)
                        .or().likeRight(PointsLedger::getBizNo, "REFUND:" + orderNo + ":")));
        int alreadyRefunded = prior.stream()
                .mapToInt(p -> p.getPoints() == null ? 0 : p.getPoints()).sum();
        int delta = points - alreadyRefunded;
        if (delta <= 0) {
            return; // 已退足（幂等）：部分退款累计已达全额，或重复执行
        }
        // R-03：原子加回，消除并发退款的丢失更新
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, userId)
                .setSql("points = COALESCE(points,0) + " + delta));
        User after = userMapper.selectById(userId);

        PointsLedger ledger = new PointsLedger();
        ledger.setUserId(userId);
        ledger.setChangeType("REFUND");
        ledger.setPoints(delta);
        ledger.setBalance((int) (long) after.getPoints());
        ledger.setBizNo(alreadyRefunded > 0 && idemSuffix != null
                ? "REFUND:" + orderNo + ":" + idemSuffix : "REFUND:" + orderNo);
        ledger.setRemark("订单取消/退款，退还抵扣积分");
        pointsLedgerMapper.insert(ledger);
    }

    /**
     * 退款时扣回该单支付赠送的积分（R-01 增量核算 + 幂等）。
     *
     * <p>扣回量 = 原发放量 - 该单已扣回量（含历次部分退款按比例扣回的
     * {@code REFUND_EARN_PART:orderNo:*} 流水）——以「累计扣回不超过原发放量」
     * 为上限闸门：部分退过再退剩余时只补扣差额，不会超过原发放量；
     * 重复执行时差额为 0，直接返回（幂等）。</p>
     *
     * <p>余额不足（用户已花掉）时按现有余额扣，不产生负积分；成长值不扣回。</p>
     */
    @Override
    @Transactional
    public void revokeEarnedPoints(Long userId, String orderNo) {
        if (userId == null || orderNo == null) {
            return;
        }
        // 找到该单的 EARN 流水，按原发放数量扣回（原单可能因倍率为 0 未发积分）
        PointsLedger earn = pointsLedgerMapper.selectOne(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getBizNo, "EARN:" + orderNo)
                .eq(PointsLedger::getChangeType, "EARN")
                .last("limit 1"));
        if (earn == null || earn.getPoints() == null || earn.getPoints() <= 0) {
            return;
        }
        // 已扣回基线：全额扣回流水（REFUND_EARN:orderNo）+ 历次部分退款按比例扣回流水
        List<PointsLedger> prior = pointsLedgerMapper.selectList(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getUserId, userId)
                .eq(PointsLedger::getChangeType, "DEDUCT")
                .and(w -> w.eq(PointsLedger::getBizNo, "REFUND_EARN:" + orderNo)
                        .or().likeRight(PointsLedger::getBizNo, "REFUND_EARN_PART:" + orderNo + ":")));
        int alreadyRevoked = prior.stream()
                .mapToInt(p -> p.getPoints() == null ? 0 : p.getPoints()).sum();
        // 全额扣回是终态动作：只要已写过 REFUND_EARN 流水（哪怕金额为 0），就视为已处理，
        // 否则余额为 0 时没有流水推进基线，后续新订单的积分会被同一退款重复扣回。
        boolean fullRevoked = prior.stream()
                .anyMatch(p -> ("REFUND_EARN:" + orderNo).equals(p.getBizNo()));
        if (fullRevoked) {
            return;
        }
        int revoke = earn.getPoints() - alreadyRevoked;
        if (revoke <= 0) {
            return; // 已扣足（幂等）：部分退款累计扣满原发放量，或重复执行
        }
        // R-03：行锁后按“实际可扣余额”扣回；流水必须记实际扣减额，
        // 否则余额被 GREATEST 截断时会记出比真实扣减更多的流水，造成账实不平
        User before = userMapper.selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getId, userId).last("FOR UPDATE"));
        if (before == null) {
            return;
        }
        long balance = before.getPoints() == null ? 0L : before.getPoints();
        int deduct = (int) Math.min(revoke, balance);
        if (deduct <= 0) {
            // 余额为 0 不写负流水，但要落一条 0 额流水推进幂等基线：否则基线永远推不动，
            // 用户从新订单获得积分后，同一笔退款会再次把新积分扣走。
            PointsLedger zero = new PointsLedger();
            zero.setUserId(before.getId());
            zero.setChangeType("DEDUCT");
            zero.setPoints(0);
            zero.setBalance((int) balance);
            zero.setBizNo("REFUND_EARN:" + orderNo);
            zero.setRemark("订单退款，扣回赠送积分（余额为 0，记 0 额流水推进幂等基线）");
            pointsLedgerMapper.insert(zero);
            return;
        }
        long newBalance = balance - deduct;
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, userId)
                .set(User::getPoints, newBalance));

        PointsLedger ledger = new PointsLedger();
        ledger.setUserId(before.getId());
        ledger.setChangeType("DEDUCT");
        ledger.setPoints(deduct);
        ledger.setBalance((int) newBalance);
        ledger.setBizNo("REFUND_EARN:" + orderNo);
        ledger.setRemark(deduct < revoke ? "订单退款，扣回赠送积分（余额不足，按实际余额扣回）" : "订单退款，扣回赠送积分");
        pointsLedgerMapper.insert(ledger);
    }

    /**
     * 部分退款按比例扣回赠送积分（P3-1）。
     *
     * <p>扣回量 = 原发放积分 × (本次退款额 / 实付额)，向下取整（宁可少扣，不让用户积分变负）。
     * 幂等键为「订单号 + 退款单号」——同一订单多次部分退款各扣各的；累计由
     * {@link #revokeEarnedPoints} 的上限闸门收敛，不会超过原发放量。</p>
     */
    @Override
    @Transactional
    public void revokeEarnedPointsPartial(Long userId, String orderNo, BigDecimal ratio, String refundNo) {
        if (userId == null || orderNo == null || refundNo == null
                || ratio == null || ratio.signum() <= 0) {
            return;
        }
        // 幂等键带订单号前缀：退款核心按 REFUND_EARN_PART:orderNo:* 汇总该单已扣回量（R-01）
        String bizNo = "REFUND_EARN_PART:" + orderNo + ":" + refundNo;
        Long existed = pointsLedgerMapper.selectCount(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getBizNo, bizNo)
                .eq(PointsLedger::getChangeType, "DEDUCT"));
        if (existed != null && existed > 0) {
            return;
        }
        PointsLedger earn = pointsLedgerMapper.selectOne(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getBizNo, "EARN:" + orderNo)
                .eq(PointsLedger::getChangeType, "EARN")
                .last("limit 1"));
        if (earn == null || earn.getPoints() == null || earn.getPoints() <= 0) {
            return;
        }
        int revoke = BigDecimal.valueOf(earn.getPoints()).multiply(ratio)
                .setScale(0, RoundingMode.DOWN).intValue();
        if (revoke <= 0) {
            return;
        }
        // R-03：行锁后按“实际可扣余额”扣回，流水记实际扣减额，保证账实一致
        User before = userMapper.selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getId, userId).last("FOR UPDATE"));
        if (before == null) {
            return;
        }
        long balance = before.getPoints() == null ? 0L : before.getPoints();
        int deduct = (int) Math.min(revoke, balance);
        if (deduct <= 0) {
            // 余额为 0 也要落 0 额流水（幂等键已存在则上面已 return），推进部分退款扣回基线
            PointsLedger zero = new PointsLedger();
            zero.setUserId(before.getId());
            zero.setChangeType("DEDUCT");
            zero.setPoints(0);
            zero.setBalance((int) balance);
            zero.setBizNo(bizNo);
            zero.setRemark("部分退款，按比例扣回赠送积分（余额为 0，记 0 额流水推进幂等基线）");
            pointsLedgerMapper.insert(zero);
            return;
        }
        long newBalance = balance - deduct;
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, userId)
                .set(User::getPoints, newBalance));

        PointsLedger ledger = new PointsLedger();
        ledger.setUserId(before.getId());
        ledger.setChangeType("DEDUCT");
        ledger.setPoints(deduct);
        ledger.setBalance((int) newBalance);
        ledger.setBizNo(bizNo);
        ledger.setRemark(deduct < revoke ? "部分退款，按比例扣回赠送积分（余额不足，按实际余额扣回）" : "部分退款，按比例扣回赠送积分");
        pointsLedgerMapper.insert(ledger);
    }
}
