package com.fresh.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.InviteRecord;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.User;
import com.fresh.mapper.InviteRecordMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.UserMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 邀请奖励口径：首单「完成（确认收货）」后才发放，按被邀请人幂等。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InviteServiceTest {

    @Mock private InviteRecordMapper inviteRecordMapper;
    @Mock private UserMapper userMapper;
    @Mock private PointsLedgerMapper pointsLedgerMapper;

    @InjectMocks private InviteService inviteService;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), InviteRecord.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), PointsLedger.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), User.class);
    }

    private InviteRecord record(int rewarded) {
        InviteRecord r = new InviteRecord();
        r.setId(1L);
        r.setInviterId(100L);
        r.setInviteeId(9L);
        r.setRewarded(rewarded);
        return r;
    }

    private User user(long id, long points) {
        User u = new User();
        u.setId(id);
        u.setPoints(points);
        return u;
    }

    @Test
    @DisplayName("首单完成后发放一次：完成事件重复触发不再发第二次")
    void rewardOnceOnCompleted() {
        InviteRecord r = record(0);
        when(inviteRecordMapper.selectOne(any())).thenReturn(r);
        when(inviteRecordMapper.update(any(), any())).thenReturn(1);
        when(inviteRecordMapper.selectCount(any())).thenReturn(1L);
        when(pointsLedgerMapper.selectCount(any())).thenReturn(0L);
        when(userMapper.selectById(100L)).thenReturn(user(100L, 100));
        when(userMapper.selectById(9L)).thenReturn(user(9L, 10));

        inviteService.rewardOnFirstCompleted(9L);
        // 模拟 DB 里 rewarded 已被置 1，重复的完成事件应直接返回
        r.setRewarded(1);
        inviteService.rewardOnFirstCompleted(9L);

        verify(userMapper, times(2)).update(any(), any());
        verify(pointsLedgerMapper, times(2)).insert(any(PointsLedger.class));
    }

    @Test
    @DisplayName("被邀请人没有邀请关系：不发放任何积分")
    void noInviteRecordNoReward() {
        when(inviteRecordMapper.selectOne(any())).thenReturn(null);

        inviteService.rewardOnFirstCompleted(9L);

        verifyNoInteractions(userMapper);
        verify(pointsLedgerMapper, never()).insert(any(PointsLedger.class));
    }

    @Test
    @DisplayName("已奖励过：直接跳过，不再抢占也不再发放")
    void alreadyRewardedSkipped() {
        when(inviteRecordMapper.selectOne(any())).thenReturn(record(1));

        inviteService.rewardOnFirstCompleted(9L);

        verify(inviteRecordMapper, never()).update(any(), any());
        verifyNoInteractions(userMapper);
    }

    @Test
    @DisplayName("并发完成事件抢不到 rewarded 标记：失败方不得重复发放")
    void concurrentLoserDoesNotAward() {
        when(inviteRecordMapper.selectOne(any())).thenReturn(record(0));
        when(inviteRecordMapper.update(any(), any())).thenReturn(0);

        inviteService.rewardOnFirstCompleted(9L);

        verifyNoInteractions(userMapper);
        verify(pointsLedgerMapper, never()).insert(any(PointsLedger.class));
    }
}
