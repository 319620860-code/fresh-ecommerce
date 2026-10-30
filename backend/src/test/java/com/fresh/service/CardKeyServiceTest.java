package com.fresh.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.BizException;
import com.fresh.entity.CardKey;
import com.fresh.entity.CardKeyBatch;
import com.fresh.entity.CouponTemplate;
import com.fresh.entity.MemberLevel;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.User;
import com.fresh.entity.UserCoupon;
import com.fresh.dto.CardKeyRedeemVO;
import com.fresh.mapper.CardKeyBatchMapper;
import com.fresh.mapper.CardKeyMapper;
import com.fresh.mapper.CouponTemplateMapper;
import com.fresh.mapper.MemberLevelMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.UserCouponMapper;
import com.fresh.mapper.UserMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 卡密核销语义：格式归一化、状态机拦截、并发下条件更新只有一人成功、失败也计频控。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CardKeyServiceTest {

    @Mock private CardKeyBatchMapper cardKeyBatchMapper;
    @Mock private CardKeyMapper cardKeyMapper;
    @Mock private UserMapper userMapper;
    @Mock private MemberLevelMapper memberLevelMapper;
    @Mock private PointsLedgerMapper pointsLedgerMapper;
    @Mock private CouponTemplateMapper couponTemplateMapper;
    @Mock private UserCouponMapper userCouponMapper;

    private CardKeyService service;

    @BeforeEach
    void setUp() {
        initTableInfo(CardKeyBatch.class);
        initTableInfo(CardKey.class);
        initTableInfo(User.class);
        initTableInfo(PointsLedger.class);
        initTableInfo(CouponTemplate.class);
        initTableInfo(UserCoupon.class);
        initTableInfo(MemberLevel.class);
        service = new CardKeyService();
        inject(service, "cardKeyBatchMapper", cardKeyBatchMapper);
        inject(service, "cardKeyMapper", cardKeyMapper);
        inject(service, "userMapper", userMapper);
        inject(service, "memberLevelMapper", memberLevelMapper);
        inject(service, "pointsLedgerMapper", pointsLedgerMapper);
        inject(service, "couponTemplateMapper", couponTemplateMapper);
        inject(service, "userCouponMapper", userCouponMapper);
    }

    // ==================== 码格式 ====================

    @Test
    void canonicalizeAcceptsRawLowercaseAndSpacedForms() {
        String dashed = "VIP-3H9K-M2Q4-7XRJ-8TNP";
        assertEquals(dashed, CardKeyService.canonicalize("vip3h9km2q47xrj8tnp"));
        assertEquals(dashed, CardKeyService.canonicalize(" VIP 3H9K M2Q4 7XRJ 8TNP "));
        assertEquals(dashed, CardKeyService.canonicalize("vip-3h9k-m2q4-7xrj-8tnp"));
    }

    @Test
    void canonicalizeRejectsWrongLength() {
        assertEquals("", CardKeyService.canonicalize("VIP-1234"));
        assertEquals("", CardKeyService.canonicalize(null));
        assertEquals("", CardKeyService.canonicalize("!!!"));
    }

    @Test
    void generatedCodeKeepsPrefixAndAmbiguityFreeBody() {
        for (int i = 0; i < 200; i++) {
            String code = CardKeyService.generateCode("VIP");
            String[] parts = code.split("-");
            assertEquals(5, parts.length);
            assertEquals("VIP", parts[0]);
            for (int g = 1; g < parts.length; g++) {
                assertEquals(4, parts[g].length());
                assertFalse(parts[g].chars().anyMatch(c -> c == 'I' || c == 'L' || c == 'O' || c == 'U'),
                        "码体不应含易混字母: " + code);
            }
            // 前缀含 I 也不影响归一化命中（回归：曾因归一化剔除 I 导致 VIP 前缀永远查不到）
            assertEquals(code, CardKeyService.canonicalize(code.replace("-", "").toLowerCase()));
        }
    }

    // ==================== 状态机拦截 ====================

    @Test
    void unknownCodeIsRejected() {
        when(cardKeyMapper.selectOne(any())).thenReturn(null);
        BizException e = assertThrows(BizException.class,
                () -> service.redeem(9_200_001L, "VIP-AAAA-BBBB-CCCC-DDDD", null));
        assertEquals("卡密不存在", e.getMessage());
    }

    @Test
    void usedCodeCannotBeRedeemedTwice() {
        when(cardKeyMapper.selectOne(any())).thenReturn(code("USED", LocalDateTime.now().plusDays(9)));
        when(cardKeyBatchMapper.selectByIdForUpdate(anyLong())).thenReturn(memberBatch());
        BizException e = assertThrows(BizException.class,
                () -> service.redeem(9_200_002L, "VIP-AAAA-BBBB-CCCC-DDDD", null));
        assertEquals("该卡密已被使用", e.getMessage());
    }

    @Test
    void revokedCodeCannotBeRedeemed() {
        when(cardKeyMapper.selectOne(any())).thenReturn(code("REVOKED", LocalDateTime.now().plusDays(9)));
        when(cardKeyBatchMapper.selectByIdForUpdate(anyLong())).thenReturn(memberBatch());
        BizException e = assertThrows(BizException.class,
                () -> service.redeem(9_200_003L, "VIP-AAAA-BBBB-CCCC-DDDD", null));
        assertEquals("该卡密已被作废", e.getMessage());
    }

    @Test
    void expiredCodeCannotBeRedeemed() {
        when(cardKeyMapper.selectOne(any())).thenReturn(code("UNUSED", LocalDateTime.now().minusDays(1)));
        when(cardKeyBatchMapper.selectByIdForUpdate(anyLong())).thenReturn(memberBatch());
        BizException e = assertThrows(BizException.class,
                () -> service.redeem(9_200_004L, "VIP-AAAA-BBBB-CCCC-DDDD", null));
        assertEquals("该卡密已过期", e.getMessage());
    }

    @Test
    void disabledBatchInvalidatesItsCodes() {
        CardKeyBatch off = memberBatch();
        off.setStatus(0);
        when(cardKeyMapper.selectOne(any())).thenReturn(code("UNUSED", LocalDateTime.now().plusDays(9)));
        when(cardKeyBatchMapper.selectByIdForUpdate(anyLong())).thenReturn(off);
        BizException e = assertThrows(BizException.class,
                () -> service.redeem(9_200_005L, "VIP-AAAA-BBBB-CCCC-DDDD", null));
        assertEquals("该卡密已失效", e.getMessage());
    }

    // ==================== 并发与到账 ====================

    @Test
    void concurrentLoserGrantsNoBenefit() {
        when(cardKeyMapper.selectOne(any())).thenReturn(code("UNUSED", LocalDateTime.now().plusDays(9)));
        when(cardKeyBatchMapper.selectByIdForUpdate(anyLong())).thenReturn(memberBatch());
        // 条件更新 0 行 = 并发里别人先核销成功
        when(cardKeyMapper.update(isNull(), any())).thenReturn(0);
        BizException e = assertThrows(BizException.class,
                () -> service.redeem(9_200_006L, "VIP-AAAA-BBBB-CCCC-DDDD", null));
        assertEquals("该卡密已被使用", e.getMessage());
        verify(userMapper, never()).update(isNull(), any());
    }

    @Test
    void memberCodeActivatesPaidLevelAndExpiry() {
        when(cardKeyMapper.selectOne(any())).thenReturn(code("UNUSED", LocalDateTime.now().plusDays(9)));
        when(cardKeyBatchMapper.selectByIdForUpdate(anyLong())).thenReturn(memberBatch());
        when(cardKeyMapper.update(isNull(), any())).thenReturn(1);
        User u = new User();
        u.setId(9_200_007L);
        u.setMemberLevelId(2L);
        u.setPaidLevelId(3L);
        u.setMemberExpireAt(LocalDateTime.now().plusDays(365));
        when(userMapper.selectById(anyLong())).thenReturn(u);
        MemberLevel gold = new MemberLevel();
        gold.setId(3L);
        gold.setName("金卡会员");
        when(memberLevelMapper.selectById(anyLong())).thenReturn(gold);

        CardKeyRedeemVO vo = service.redeem(9_200_007L, "vipaaaabbbbccccdddd", null);
        assertEquals("MEMBER", vo.getBenefitType());
        assertNotNull(vo.getMemberExpireAt());
        verify(userMapper).update(isNull(), any(Wrapper.class));
        assertFalse(vo.getText().isEmpty());
    }

    @Test
    void pointsCodeWritesIdempotentLedger() {
        CardKeyBatch batch = memberBatch();
        batch.setBenefitType("POINTS");
        batch.setPoints(500);
        when(cardKeyBatchMapper.selectByIdForUpdate(anyLong())).thenReturn(batch);
        when(cardKeyMapper.selectOne(any())).thenReturn(code("UNUSED", LocalDateTime.now().plusDays(9)));
        when(cardKeyMapper.update(isNull(), any())).thenReturn(1);
        User u = new User();
        u.setId(9_200_008L);
        u.setPoints(200L);
        when(userMapper.selectById(anyLong())).thenReturn(u);
        when(pointsLedgerMapper.selectCount(any())).thenReturn(0L);

        CardKeyRedeemVO vo = service.redeem(9_200_008L, "PTS-AAAA-BBBB-CCCC-DDDD", null);
        assertEquals(500, vo.getPoints());
        verify(pointsLedgerMapper).insert(any(PointsLedger.class));
    }

    @Test
    void couponCodeMissingTemplateDoesNotConsumeSilently() {
        CardKeyBatch batch = memberBatch();
        batch.setBenefitType("COUPON");
        batch.setCouponTemplateId(77L);
        when(cardKeyBatchMapper.selectByIdForUpdate(anyLong())).thenReturn(batch);
        when(cardKeyMapper.selectOne(any())).thenReturn(code("UNUSED", LocalDateTime.now().plusDays(9)));
        when(cardKeyMapper.update(isNull(), any())).thenReturn(1);
        when(couponTemplateMapper.selectById(77L)).thenReturn(null);
        User u = new User();
        u.setId(9_200_009L);
        when(userMapper.selectById(anyLong())).thenReturn(u);

        BizException e = assertThrows(BizException.class,
                () -> service.redeem(9_200_009L, "CPN-AAAA-BBBB-CCCC-DDDD", null));
        assertEquals("该卡密对应的券已下架，请联系客服", e.getMessage());
    }

    // ==================== 频控 ====================

    @Test
    void failedAttemptsStillBurnThrottleWindow() {
        when(cardKeyMapper.selectOne(any())).thenReturn(null);
        long userId = 9_200_010L;
        BizException first = assertThrows(BizException.class,
                () -> service.redeem(userId, "VIP-AAAA-BBBB-CCCC-DDDD", null));
        assertEquals("卡密不存在", first.getMessage());
        // 失败同样占窗口：卡密是猜码面，失败不计数等于给穷举留口子
        BizException second = assertThrows(BizException.class,
                () -> service.redeem(userId, "VIP-AAAA-BBBB-CCCC-DDDE", null));
        assertEquals("操作过于频繁，请稍后再试", second.getMessage());
    }

    // ==================== 测试夹具 ====================

    private static void initTableInfo(Class<?> entity) {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), entity);
    }

    private static CardKey code(String status, LocalDateTime expireAt) {
        CardKey k = new CardKey();
        k.setId(1L);
        k.setCode("VIP-AAAA-BBBB-CCCC-DDDD");
        k.setBatchId(1L);
        k.setStatus(status);
        k.setExpireAt(expireAt);
        return k;
    }

    private static CardKeyBatch memberBatch() {
        CardKeyBatch b = new CardKeyBatch();
        b.setId(1L);
        b.setBatchNo("CARD-TEST");
        b.setName("测试批次");
        b.setBenefitType("MEMBER");
        b.setMemberLevelId(3L);
        b.setDurationDays(365);
        b.setCodePrefix("VIP");
        b.setQuantity(1);
        b.setStartAt(LocalDateTime.now().minusDays(1));
        b.setEndAt(LocalDateTime.now().plusDays(30));
        b.setStatus(1);
        return b;
    }

    private static void inject(Object target, String field, Object value) {
        try {
            java.lang.reflect.Field f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
