package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.MemberLevel;
import com.fresh.entity.Order;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.User;
import com.fresh.mapper.MemberLevelMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.NotificationService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 下单返积分必须按「生效等级」算倍率：卡密激活的付费会员成长值还在普通档，
 * 若按成长值等级取 pointsRate，1.5 倍权益只体现在折扣与领券，返积分这一环静默按 1.0 入账。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MemberPaidLevelPointsRateTest {

    @Mock private UserMapper userMapper;
    @Mock private MemberLevelMapper memberLevelMapper;
    @Mock private PointsLedgerMapper pointsLedgerMapper;
    @Mock private NotificationService notificationService;

    private MemberServiceImpl service;

    @BeforeEach
    void setUp() throws Exception {
        for (Class<?> c : new Class<?>[]{User.class, PointsLedger.class, MemberLevel.class}) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), c);
        }
        service = new MemberServiceImpl();
        inject("userMapper", userMapper);
        inject("memberLevelMapper", memberLevelMapper);
        inject("pointsLedgerMapper", pointsLedgerMapper);
        inject("notificationService", notificationService);
    }

    private void inject(String name, Object value) throws Exception {
        Field f = MemberServiceImpl.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(service, value);
    }

    private User paidGoldMember() {
        User u = new User();
        u.setId(7L);
        u.setMemberLevelId(1L);            // 成长值还在普通档
        u.setPaidLevelId(3L);              // 卡密激活金卡
        u.setMemberExpireAt(LocalDateTime.now().plusDays(20));
        u.setGrowth(0);
        u.setPoints(0L);
        return u;
    }

    private MemberLevel level(long id, String name, String discountRate, String pointsRate) {
        MemberLevel l = new MemberLevel();
        l.setId(id);
        l.setName(name);
        l.setDiscountRate(new BigDecimal(discountRate));
        l.setPointsRate(new BigDecimal(pointsRate));
        return l;
    }

    @Test
    @DisplayName("付费金卡会员消费 100 元按 1.5 倍入账，而不是成长值档的 1.0 倍")
    void grantOrderPointsUsesEffectiveLevel() {
        Order o = new Order();
        o.setId(1L);
        o.setOrderNo("F20261102000001");
        o.setUserId(7L);
        o.setPayAmount(new BigDecimal("100.00"));

        when(pointsLedgerMapper.selectCount(any())).thenReturn(0L);
        when(userMapper.selectById(7L)).thenReturn(paidGoldMember());
        when(memberLevelMapper.selectById(1L)).thenReturn(level(1, "普通会员", "1.00", "1.00"));
        when(memberLevelMapper.selectById(3L)).thenReturn(level(3, "金卡会员", "0.90", "1.50"));
        when(memberLevelMapper.selectOne(any())).thenReturn(null);

        service.grantOrderPoints(o);

        ArgumentCaptor<PointsLedger> cap = ArgumentCaptor.forClass(PointsLedger.class);
        verify(pointsLedgerMapper).insert(cap.capture());
        // 每周三会员日翻倍是既有规则，与本次口径无关，期望值随之取档
        int doubled = LocalDate.now().getDayOfWeek() == DayOfWeek.WEDNESDAY ? 2 : 1;
        assertEquals(150 * doubled, cap.getValue().getPoints());
    }

    @Test
    @DisplayName("付费到期后回落到成长值等级（1.0 倍），不是继续按付费档给积分")
    void expiredPaidMemberFallsBackToGrowthLevel() {
        Order o = new Order();
        o.setId(2L);
        o.setOrderNo("F20261102000002");
        o.setUserId(7L);
        o.setPayAmount(new BigDecimal("100.00"));

        User expired = paidGoldMember();
        expired.setMemberExpireAt(LocalDateTime.now().minusDays(1));
        when(pointsLedgerMapper.selectCount(any())).thenReturn(0L);
        when(userMapper.selectById(7L)).thenReturn(expired);
        when(memberLevelMapper.selectById(1L)).thenReturn(level(1, "普通会员", "1.00", "1.00"));
        when(memberLevelMapper.selectById(3L)).thenReturn(level(3, "金卡会员", "0.90", "1.50"));
        when(memberLevelMapper.selectOne(any())).thenReturn(null);

        service.grantOrderPoints(o);

        ArgumentCaptor<PointsLedger> cap = ArgumentCaptor.forClass(PointsLedger.class);
        verify(pointsLedgerMapper).insert(cap.capture());
        int doubled = LocalDate.now().getDayOfWeek() == DayOfWeek.WEDNESDAY ? 2 : 1;
        assertEquals(100 * doubled, cap.getValue().getPoints());
    }
}
