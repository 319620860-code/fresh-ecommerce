package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.entity.InviteRecord;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.User;
import com.fresh.mapper.InviteRecordMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 邀请有礼（市场拉新）：用户邀请码 = FD + base36(userId) 左补零至 4 位；
 * 新用户注册时填写邀请码 → 绑定关系（被邀请人唯一）→ 好友首单完成（确认收货）后双方各得 50 积分（按被邀请人幂等）。
 */
@Service
public class InviteService {

    private static final String PREFIX = "FD";
    private static final int REWARD_POINTS = 50;

    @Autowired
    private InviteRecordMapper inviteRecordMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private PointsLedgerMapper pointsLedgerMapper;

    /** 好友注册填写邀请码并完成首单收货后，双方各得 50 积分 */
    public Map<String, Object> my(Long userId) {
        String code = codeOf(userId);
        List<InviteRecord> rows = inviteRecordMapper.selectList(new LambdaQueryWrapper<InviteRecord>()
                .eq(InviteRecord::getInviterId, userId));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("code", code);
        long rewardedCount = rows.stream().filter(r -> r.getRewarded() != null && r.getRewarded() == 1).count();
        data.put("invitedCount", rows.size());
        data.put("rewardedCount", rewardedCount);
        data.put("pointsEarned", rewardedCount * REWARD_POINTS);
        data.put("rewardPoints", REWARD_POINTS);
        data.put("rewardText", "好友注册填写邀请码并完成首单收货后，双方各得 " + REWARD_POINTS + " 积分");
        return data;
    }

    /** 解析邀请码 → 邀请人（必须是正常状态的消费者）；非法/不可用直接拒绝注册 */
    public Long resolveInviter(String code) {
        String c = code == null ? "" : code.trim().toUpperCase();
        if (!c.matches("^FD[0-9A-Z]{1,8}$")) {
            throw new BizException("邀请码不存在");
        }
        long inviterId;
        try {
            inviterId = Long.parseLong(c.substring(PREFIX.length()), 36);
        } catch (NumberFormatException e) {
            throw new BizException("邀请码不存在");
        }
        User inviter = userMapper.selectById(inviterId);
        if (inviter == null) {
            throw new BizException("邀请码不存在");
        }
        if (!"USER".equals(inviter.getRole()) || inviter.getStatus() == null || inviter.getStatus() != 1) {
            throw new BizException("邀请码不可用");
        }
        return inviterId;
    }

    /** 绑定邀请关系并发放双向积分（被邀请人唯一；重复绑定静默跳过，不阻断注册） */
    @Transactional
    public void bind(Long inviterId, Long inviteeId, String code) {
        if (inviterId == null || inviteeId == null || inviterId.equals(inviteeId)) {
            return;
        }
        InviteRecord record = new InviteRecord();
        record.setInviterId(inviterId);
        record.setInviteeId(inviteeId);
        record.setCode(code == null ? codeOf(inviterId) : code.trim().toUpperCase());
        record.setRewarded(0);
        record.setCreatedAt(LocalDateTime.now());
        try {
            inviteRecordMapper.insert(record);
        } catch (DuplicateKeyException e) {
            return;
        }
        // 注册仅建立关系；奖励在好友首单完成（确认收货）后发放（rewardOnFirstCompleted），防批量注册刷分
    }

    /**
     * 好友首单完成（确认收货）后发放双向奖励。
     *
     * <p>幂等：rewarded 标记用条件更新抢占（并发确认收货只有一个赢家）+ 积分流水 bizNo 唯一；
     * 未完成/已取消/已退款的订单不会走到这里。邀请人按日封顶 10 单。</p>
     */
    @Transactional
    public void rewardOnFirstCompleted(Long inviteeId) {
        InviteRecord record = inviteRecordMapper.selectOne(new LambdaQueryWrapper<InviteRecord>()
                .eq(InviteRecord::getInviteeId, inviteeId).last("limit 1"));
        if (record == null || (record.getRewarded() != null && record.getRewarded() == 1)) {
            return;
        }
        // CAS 抢占：并发的两次完成事件只有一个能把 rewarded 从 0 改成 1
        int claimed = inviteRecordMapper.update(null, new LambdaUpdateWrapper<InviteRecord>()
                .eq(InviteRecord::getId, record.getId())
                .eq(InviteRecord::getRewarded, 0)
                .set(InviteRecord::getRewarded, 1));
        if (claimed == 0) {
            return;
        }
        Long todayCount = inviteRecordMapper.selectCount(new LambdaQueryWrapper<InviteRecord>()
                .eq(InviteRecord::getInviterId, record.getInviterId())
                .ge(InviteRecord::getCreatedAt, java.time.LocalDate.now().atStartOfDay()));
        if (todayCount == null || todayCount <= 10) {
            award(record.getInviterId(), "INVITE:" + inviteeId, "邀请新用户奖励");
        }
        award(inviteeId, "INVITED:" + inviteeId, "接受邀请新人奖励");
    }

    private void award(Long userId, String bizNo, String remark) {
        Long existed = pointsLedgerMapper.selectCount(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getBizNo, bizNo));
        if (existed != null && existed > 0) {
            return;
        }
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, userId)
                .setSql("points = COALESCE(points,0) + " + REWARD_POINTS));
        User after = userMapper.selectById(userId);
        PointsLedger ledger = new PointsLedger();
        ledger.setUserId(userId);
        ledger.setChangeType("EARN");
        ledger.setPoints(REWARD_POINTS);
        ledger.setBalance(after == null || after.getPoints() == null ? 0 : (int) (long) after.getPoints());
        ledger.setBizNo(bizNo);
        ledger.setRemark(remark);
        ledger.setExpired(0);
        ledger.setExpireAt(LocalDateTime.now().plusDays(365));
        pointsLedgerMapper.insert(ledger);
    }

    public static String codeOf(Long userId) {
        String b = Long.toString(userId == null ? 0 : userId, 36).toUpperCase();
        while (b.length() < 4) {
            b = "0" + b;
        }
        return PREFIX + b;
    }
}
