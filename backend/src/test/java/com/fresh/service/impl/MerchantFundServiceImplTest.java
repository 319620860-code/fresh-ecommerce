package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.BizException;
import com.fresh.entity.Merchant;
import com.fresh.entity.MerchantFundLedger;
import com.fresh.entity.MerchantSettlement;
import com.fresh.entity.MerchantWithdrawal;
import com.fresh.entity.User;
import com.fresh.mapper.MerchantFundLedgerMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.MerchantSettlementMapper;
import com.fresh.mapper.MerchantWithdrawalMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.AlipayGatewayService;
import com.fresh.service.NotificationService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 提现核心闭环回归：审核打款/线上转账查单/失败回滚/幂等/风控/退款冲回平台垫付。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MerchantFundServiceImplTest {

    @Mock
    private MerchantMapper merchantMapper;
    @Mock
    private MerchantSettlementMapper settlementMapper;
    @Mock
    private MerchantWithdrawalMapper withdrawalMapper;
    @Mock
    private MerchantFundLedgerMapper ledgerMapper;
    @Mock
    private AlipayGatewayService alipayGatewayService;
    @Mock
    private NotificationService notificationService;
    @Mock
    private UserMapper userMapper;
    @Mock
    private PlatformTransactionManager transactionManager;

    /** 服务实例：构造注入事务模板，其余依赖用反射注入（Mockito 构造注入成功后不会再做字段注入） */
    private MerchantFundServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Merchant.class);
        TableInfoHelper.initTableInfo(assistant, MerchantWithdrawal.class);
        TableInfoHelper.initTableInfo(assistant, MerchantSettlement.class);
        TableInfoHelper.initTableInfo(assistant, MerchantFundLedger.class);
        TableInfoHelper.initTableInfo(assistant, User.class);
    }

    @BeforeEach
    void setUp() {
        // TransactionTemplate 需要事务状态；单测里提交/回滚都是空操作
        TransactionStatus status = mock(TransactionStatus.class);
        when(transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(status);
        service = new MerchantFundServiceImpl(transactionManager);
        ReflectionTestUtils.setField(service, "merchantMapper", merchantMapper);
        ReflectionTestUtils.setField(service, "settlementMapper", settlementMapper);
        ReflectionTestUtils.setField(service, "withdrawalMapper", withdrawalMapper);
        ReflectionTestUtils.setField(service, "ledgerMapper", ledgerMapper);
        ReflectionTestUtils.setField(service, "alipayGatewayService", alipayGatewayService);
        ReflectionTestUtils.setField(service, "notificationService", notificationService);
        ReflectionTestUtils.setField(service, "userMapper", userMapper);
        ReflectionTestUtils.setField(service, "commissionRate", new BigDecimal("0.05"));
        ReflectionTestUtils.setField(service, "singleMax", new BigDecimal("50000"));
        ReflectionTestUtils.setField(service, "dailyMax", new BigDecimal("100000"));
        ReflectionTestUtils.setField(service, "dailyCount", 3);
        ReflectionTestUtils.setField(service, "accountCooldownHours", 24L);
        ReflectionTestUtils.setField(service, "retryMaxMinutes", 60);
        ReflectionTestUtils.setField(service, "transferOnline", false);
        when(withdrawalMapper.selectList(any())).thenReturn(Collections.emptyList());
    }

    private Merchant merchant(BigDecimal balance, BigDecimal frozen, String account) {
        Merchant m = new Merchant();
        m.setId(1L);
        m.setShopName("鲜达一号店");
        m.setBalance(balance);
        m.setFrozenBalance(frozen);
        m.setWithdrawAccount(account);
        return m;
    }

    private MerchantWithdrawal withdrawal(Long id, String status, BigDecimal amount) {
        MerchantWithdrawal w = new MerchantWithdrawal();
        w.setId(id);
        w.setWithdrawalNo("W202611050001");
        w.setMerchantId(1L);
        w.setAmount(amount);
        w.setStatus(status);
        w.setChannel("OFFLINE");
        w.setRetryCount(0);
        w.setApplyTime(LocalDateTime.now());
        return w;
    }

    private MerchantFundLedger captureLedger(String type) {
        ArgumentCaptor<MerchantFundLedger> captor = ArgumentCaptor.forClass(MerchantFundLedger.class);
        verify(ledgerMapper, org.mockito.Mockito.atLeastOnce()).insert(captor.capture());
        return captor.getAllValues().stream()
                .filter(l -> type.equals(l.getBizType()))
                .findFirst().orElse(null);
    }

    @Test
    @DisplayName("提现申请：原子扣余额并冻结，同时记 FREEZE 流水")
    void applyWithdrawalFreezesBalanceAndWritesLedger() {
        when(merchantMapper.selectById(1L)).thenReturn(merchant(new BigDecimal("500"), BigDecimal.ZERO, null));
        when(merchantMapper.update(any(), any())).thenReturn(1);

        MerchantWithdrawal w = service.applyWithdrawal(1L, new BigDecimal("100"), "测试提现");

        assertEquals("APPLIED", w.getStatus());
        verify(withdrawalMapper).insert(any(MerchantWithdrawal.class));
        MerchantFundLedger ledger = captureLedger(MerchantFundLedger.FREEZE);
        assertEquals(0, new BigDecimal("100").compareTo(ledger.getAmount()));
        assertEquals(w.getWithdrawalNo(), ledger.getBizNo());
    }

    @Test
    @DisplayName("并发提现不超额：余额条件扣减失败直接拒绝")
    void applyWithdrawalRejectsWhenBalanceInsufficient() {
        when(merchantMapper.selectById(1L)).thenReturn(merchant(new BigDecimal("10"), BigDecimal.ZERO, null));
        when(merchantMapper.update(any(), any())).thenReturn(0);

        assertThrows(BizException.class,
                () -> service.applyWithdrawal(1L, new BigDecimal("100"), null));
        verify(withdrawalMapper, never()).insert(any(MerchantWithdrawal.class));
    }

    @Test
    @DisplayName("风控：单日累计/次数超限拒绝申请")
    void applyWithdrawalRejectsWhenDailyLimitExceeded() {
        MerchantWithdrawal today1 = withdrawal(2L, "PAID", new BigDecimal("60000"));
        MerchantWithdrawal today2 = withdrawal(3L, "APPLIED", new BigDecimal("40000"));
        when(withdrawalMapper.selectList(any())).thenReturn(List.of(today1, today2));

        assertThrows(BizException.class,
                () -> service.applyWithdrawal(1L, new BigDecimal("100"), null));
        verify(merchantMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("额度口径：只统计 APPLIED/PROCESSING/PAID，失败/驳回不占当日额度可重提")
    void failedWithdrawalDoesNotConsumeDailyQuota() {
        // 查询条件本身已排除 FAILED/REJECTED，这里返回空集模拟「今日无占用额度的单」
        when(withdrawalMapper.selectList(any())).thenReturn(List.of());
        when(merchantMapper.selectById(1L)).thenReturn(merchant(new BigDecimal("500"), BigDecimal.ZERO, null));
        when(merchantMapper.update(any(), any())).thenReturn(1);

        MerchantWithdrawal w = service.applyWithdrawal(1L, new BigDecimal("100"), "失败后重提");

        assertEquals("APPLIED", w.getStatus());
        verify(withdrawalMapper).insert(any(MerchantWithdrawal.class));

        // 断言额度统计口径：只含三种占用状态，不含 FAILED / REJECTED
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class);
        verify(withdrawalMapper, atLeastOnce()).selectList(captor.capture());
        // 触发 SQL 片段生成后再取参数（MyBatis-Plus 的 in 值在表达式生成时写入参数表）
        captor.getValue().getSqlSegment();
        java.util.Collection<Object> params = captor.getValue().getParamNameValuePairs().values();
        assertTrue(params.containsAll(List.of("APPLIED", "PROCESSING", "PAID")), String.valueOf(params));
        assertFalse(params.contains("FAILED"), String.valueOf(params));
        assertFalse(params.contains("REJECTED"), String.valueOf(params));
    }

    @Test
    @DisplayName("线下打款：APPLIED→PAID，扣冻结额并记 PAYOUT 流水")
    void auditOfflineMarksPaidAndDeductsFrozen() {
        MerchantWithdrawal w = withdrawal(10L, "APPLIED", new BigDecimal("100"));
        when(withdrawalMapper.selectById(10L)).thenReturn(w);
        when(merchantMapper.selectById(1L)).thenReturn(merchant(new BigDecimal("500"), new BigDecimal("100"), null));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);

        service.auditWithdrawal(10L, true, "已线下打款", "B202611050001", null, 99L);

        verify(withdrawalMapper).update(any(), any());
        verify(merchantMapper).update(any(), any());
        MerchantFundLedger ledger = captureLedger(MerchantFundLedger.PAYOUT);
        assertEquals(0, new BigDecimal("100").compareTo(ledger.getAmount()));
    }

    @Test
    @DisplayName("重复审核：已处理单直接拒绝，不重复打款")
    void duplicateAuditRejected() {
        MerchantWithdrawal w = withdrawal(10L, "PAID", new BigDecimal("100"));
        when(withdrawalMapper.selectById(10L)).thenReturn(w);

        assertThrows(BizException.class,
                () -> service.auditWithdrawal(10L, true, null, "B202611050001", null, 99L));
        verify(withdrawalMapper, never()).update(any(), any());
        verify(ledgerMapper, never()).insert(any(MerchantFundLedger.class));
    }

    @Test
    @DisplayName("线上转账受理中 → 查单成功 → PAID + 扣冻结 + PAYOUT 流水")
    void onlineTransferDealingThenQuerySuccess() {
        ReflectionTestUtils.setField(service, "transferOnline", true);
        when(alipayGatewayService.enabled()).thenReturn(true);
        when(alipayGatewayService.certMode()).thenReturn(true);
        MerchantWithdrawal w = withdrawal(11L, "APPLIED", new BigDecimal("100"));
        when(withdrawalMapper.selectById(11L)).thenReturn(w);
        when(merchantMapper.selectById(1L)).thenReturn(
                merchant(new BigDecimal("400"), new BigDecimal("100"), "2088000000000001"));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        when(alipayGatewayService.transferToAlipay(any(), any(), any(), any(), any()))
                .thenReturn(new AlipayGatewayService.TransferResult(
                        true, "2026110500001", "DEALING", null, null));
        when(alipayGatewayService.queryTransfer(any(), any()))
                .thenReturn(new AlipayGatewayService.TransferQueryResult(
                        true, "SUCCESS", "2026110500001", null, null, null));

        service.auditWithdrawal(11L, true, "线上转账", null, null, 99L);

        verify(alipayGatewayService).transferToAlipay(any(), any(), any(), any(), any());
        verify(alipayGatewayService).queryTransfer(any(), any());
        verify(merchantMapper).update(any(), any());
        MerchantFundLedger ledger = captureLedger(MerchantFundLedger.PAYOUT);
        assertEquals("W202611050001", ledger.getBizNo());
    }

    @Test
    @DisplayName("线上转账明确失败：FAILED + 解冻退回余额 + PAYOUT_FAIL 流水 + 告警")
    void onlineTransferDefinitiveFailureRollsBack() {
        ReflectionTestUtils.setField(service, "transferOnline", true);
        when(alipayGatewayService.enabled()).thenReturn(true);
        when(alipayGatewayService.certMode()).thenReturn(true);
        MerchantWithdrawal w = withdrawal(12L, "APPLIED", new BigDecimal("100"));
        when(withdrawalMapper.selectById(12L)).thenReturn(w);
        when(merchantMapper.selectById(1L)).thenReturn(
                merchant(new BigDecimal("400"), new BigDecimal("100"), "2088000000000001"));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        when(alipayGatewayService.transferToAlipay(any(), any(), any(), any(), any()))
                .thenReturn(new AlipayGatewayService.TransferResult(
                        false, null, null, "NO_PAYEE", "收款账户不存在"));
        User admin = new User();
        admin.setId(7L);
        when(userMapper.selectList(any())).thenReturn(List.of(admin));

        service.auditWithdrawal(12L, true, "线上转账", null, null, 99L);

        verify(alipayGatewayService).transferToAlipay(any(), any(), any(), any(), any());
        verify(merchantMapper).update(any(), any());
        MerchantFundLedger ledger = captureLedger(MerchantFundLedger.PAYOUT_FAIL);
        assertEquals(0, new BigDecimal("100").compareTo(ledger.getAmount()));
        verify(notificationService).create(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("超时/网络异常禁止判失败：查单也失败时保持 PROCESSING 并退避")
    void onlineTransferAmbiguousStaysProcessing() {
        ReflectionTestUtils.setField(service, "transferOnline", true);
        when(alipayGatewayService.enabled()).thenReturn(true);
        when(alipayGatewayService.certMode()).thenReturn(true);
        MerchantWithdrawal w = withdrawal(13L, "APPLIED", new BigDecimal("100"));
        when(withdrawalMapper.selectById(13L)).thenReturn(w);
        when(merchantMapper.selectById(1L)).thenReturn(
                merchant(new BigDecimal("400"), new BigDecimal("100"), "2088000000000001"));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        when(alipayGatewayService.transferToAlipay(any(), any(), any(), any(), any()))
                .thenReturn(new AlipayGatewayService.TransferResult(
                        false, null, null, "TRANSFER_ERROR", "Read timed out"));
        when(alipayGatewayService.queryTransfer(any(), any()))
                .thenReturn(new AlipayGatewayService.TransferQueryResult(
                        false, null, null, null, "QUERY_ERROR", "Read timed out"));

        service.auditWithdrawal(13L, true, "线上转账", null, null, 99L);

        // 只有状态机推进（APPLIED→PROCESSING、退避），没有打款/解冻/记账
        verify(withdrawalMapper, times(2)).update(any(), any());
        verify(merchantMapper, never()).update(any(), any());
        verify(ledgerMapper, never()).insert(any(MerchantFundLedger.class));
    }

    @Test
    @DisplayName("定时确认幂等：同一单只扣一次冻结、只记一笔 PAYOUT")
    void confirmProcessingIdempotent() {
        MerchantWithdrawal w = withdrawal(14L, "PROCESSING", new BigDecimal("100"));
        w.setChannel("ALIPAY_TRANSFER");
        w.setChannelOrderId("2026110500002");
        when(withdrawalMapper.selectList(any()))
                .thenReturn(List.of(w))
                .thenReturn(Collections.emptyList());
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.selectById(1L)).thenReturn(
                merchant(new BigDecimal("400"), new BigDecimal("100"), "2088000000000001"));
        when(alipayGatewayService.queryTransfer(any(), any()))
                .thenReturn(new AlipayGatewayService.TransferQueryResult(
                        true, "SUCCESS", "2026110500002", null, null, null));

        assertEquals(1, service.confirmProcessingWithdrawals(50));
        assertEquals(0, service.confirmProcessingWithdrawals(50));

        verify(merchantMapper, times(1)).update(any(), any());
        verify(ledgerMapper, times(1)).insert(any(MerchantFundLedger.class));
    }

    @Test
    @DisplayName("受理中（DEALING）：写退避与渠道状态，不扣冻结、不记账")
    void confirmProcessingDealingBacksOff() {
        MerchantWithdrawal w = withdrawal(15L, "PROCESSING", new BigDecimal("100"));
        w.setChannel("ALIPAY_TRANSFER");
        w.setChannelOrderId("2026110500003");
        when(withdrawalMapper.selectList(any())).thenReturn(List.of(w));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        when(alipayGatewayService.queryTransfer(any(), any()))
                .thenReturn(new AlipayGatewayService.TransferQueryResult(
                        true, "DEALING", "2026110500003", null, null, null));

        service.confirmProcessingWithdrawals(50);

        verify(withdrawalMapper).update(any(), any());
        verify(merchantMapper, never()).update(any(), any());
        verify(ledgerMapper, never()).insert(any(MerchantFundLedger.class));
    }

    @Test
    @DisplayName("退款冲回余额不足：实际冲回记 REVERSE，差额记 PLATFORM_ADVANCE")
    void reverseOnRefundRecordsPlatformAdvance() {
        when(settlementMapper.selectCount(any())).thenReturn(1L);
        when(merchantMapper.selectById(1L)).thenReturn(merchant(new BigDecimal("10"), BigDecimal.ZERO, null));
        when(merchantMapper.update(any(), any())).thenReturn(1);

        service.reverseOnRefund(1L, "O20261105001", new BigDecimal("30"), "R20261105001");

        ArgumentCaptor<MerchantFundLedger> captor = ArgumentCaptor.forClass(MerchantFundLedger.class);
        verify(ledgerMapper, times(2)).insert(captor.capture());
        MerchantFundLedger reverse = captor.getAllValues().stream()
                .filter(l -> MerchantFundLedger.REVERSE.equals(l.getBizType())).findFirst().orElseThrow();
        MerchantFundLedger advance = captor.getAllValues().stream()
                .filter(l -> MerchantFundLedger.PLATFORM_ADVANCE.equals(l.getBizType())).findFirst().orElseThrow();
        // 退款 30 按 5% 佣金冲回 28.50：余额 10 全扣，差额 18.50 平台垫付
        assertEquals(0, new BigDecimal("10").compareTo(reverse.getAmount()));
        assertEquals(0, new BigDecimal("18.50").compareTo(advance.getAmount()));
        assertEquals("R20261105001", advance.getBizNo());
    }

    @Test
    @DisplayName("收款账号冷却期：非首次变更且未过冷却期时拒绝")
    void withdrawAccountChangeRespectsCooldown() {
        Merchant m = merchant(new BigDecimal("100"), BigDecimal.ZERO, "2088000000000001");
        m.setWithdrawAccountChangedAt(LocalDateTime.now().minusHours(2));
        when(merchantMapper.selectById(1L)).thenReturn(m);

        assertThrows(BizException.class,
                () -> service.updateWithdrawAccount(1L, "2088000000000002"));
        verify(merchantMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("收款账号首次设置不受冷却期限制")
    void firstWithdrawAccountSetupAllowed() {
        Merchant m = merchant(new BigDecimal("100"), BigDecimal.ZERO, null);
        when(merchantMapper.selectById(1L)).thenReturn(m);

        service.updateWithdrawAccount(1L, "2088000000000001");

        verify(merchantMapper).update(any(), any());
    }
}
