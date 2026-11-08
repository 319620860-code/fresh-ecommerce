package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.common.BizException;
import com.fresh.entity.Merchant;
import com.fresh.entity.MerchantFundLedger;
import com.fresh.entity.MerchantSettlement;
import com.fresh.entity.MerchantWithdrawal;
import com.fresh.entity.Order;
import com.fresh.entity.Payment;
import com.fresh.entity.User;
import com.fresh.mapper.MerchantFundLedgerMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.MerchantSettlementMapper;
import com.fresh.mapper.MerchantWithdrawalMapper;
import com.fresh.mapper.PaymentMapper;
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
import static org.junit.jupiter.api.Assertions.assertNull;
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
    private PaymentMapper paymentMapper;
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
        TableInfoHelper.initTableInfo(assistant, Payment.class);
        TableInfoHelper.initTableInfo(assistant, Order.class);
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
        ReflectionTestUtils.setField(service, "paymentMapper", paymentMapper);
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

    /** 同一提现单的全部流水（PAYOUT/UNFREEZE/PLATFORM_ADVANCE 等），用于校验「合计 = 实际出账」。 */
    private List<MerchantFundLedger> ledgersByBizNo(String bizNo) {
        ArgumentCaptor<MerchantFundLedger> captor = ArgumentCaptor.forClass(MerchantFundLedger.class);
        verify(ledgerMapper, org.mockito.Mockito.atLeastOnce()).insert(captor.capture());
        return captor.getAllValues().stream()
                .filter(l -> bizNo.equals(l.getBizNo()))
                .collect(java.util.stream.Collectors.toList());
    }

    private BigDecimal ledgerTotal(String bizNo) {
        return ledgersByBizNo(bizNo).stream()
                .map(l -> l.getAmount() == null ? BigDecimal.ZERO : l.getAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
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
        // 条件更新成功（冻结额足够）：deductFrozen 实际扣减 100
        when(merchantMapper.update(any(), any())).thenReturn(1);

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
        // 条件更新成功（冻结额足够）：deductFrozen 实际扣减 100
        when(merchantMapper.update(any(), any())).thenReturn(1);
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
        assertEquals(0, new BigDecimal("100").compareTo(ledger.getAmount()));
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
        // 解冻的条件更新命中 1 行：冻结额 100 足够解冻 100
        when(merchantMapper.update(any(), any())).thenReturn(1);
        when(alipayGatewayService.transferToAlipay(any(), any(), any(), any(), any()))
                .thenReturn(new AlipayGatewayService.TransferResult(
                        false, null, null, "NO_PAYEE", "收款账户不存在"));
        User admin = new User();
        admin.setId(7L);
        when(userMapper.selectList(any())).thenReturn(List.of(admin));

        service.auditWithdrawal(12L, true, "线上转账", null, null, 99L);

        verify(alipayGatewayService).transferToAlipay(any(), any(), any(), any(), any());
        verify(merchantMapper).update(any(), any());
        // 解冻必须是条件更新（frozen_balance >= 应解冻额），不能退回 GREATEST 抹平缺口
        ArgumentCaptor<LambdaUpdateWrapper> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(merchantMapper).update(any(), updateCaptor.capture());
        String sqlSet = updateCaptor.getValue().getSqlSet();
        assertTrue(sqlSet.contains("frozen_balance = frozen_balance - 100"), sqlSet);
        assertTrue(sqlSet.contains("balance = balance + 100"), sqlSet);
        assertTrue(updateCaptor.getValue().getSqlSegment().contains("frozen_balance >="),
                updateCaptor.getValue().getSqlSegment());
        MerchantFundLedger ledger = captureLedger(MerchantFundLedger.PAYOUT_FAIL);
        assertEquals(0, new BigDecimal("100").compareTo(ledger.getAmount()));
        verify(notificationService).create(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("线上转账失败且冻结额不足：按实际冻结额解冻，缺口单独告警，不用 GREATEST 抹平")
    void onlineTransferFailureFrozenInsufficientReleasesAvailable() {
        ReflectionTestUtils.setField(service, "transferOnline", true);
        when(alipayGatewayService.enabled()).thenReturn(true);
        when(alipayGatewayService.certMode()).thenReturn(true);
        MerchantWithdrawal w = withdrawal(16L, "APPLIED", new BigDecimal("100"));
        when(withdrawalMapper.selectById(16L)).thenReturn(w);
        // 审核前置校验时冻结 100 足够；期间被并发提走 40，解冻时只剩 60
        Merchant before = merchant(new BigDecimal("400"), new BigDecimal("100"), "2088000000000001");
        Merchant after = merchant(new BigDecimal("400"), new BigDecimal("60"), "2088000000000001");
        when(merchantMapper.selectById(1L)).thenReturn(before, after);
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.update(any(), any())).thenReturn(1);
        when(alipayGatewayService.transferToAlipay(any(), any(), any(), any(), any()))
                .thenReturn(new AlipayGatewayService.TransferResult(
                        false, null, null, "NO_PAYEE", "收款账户不存在"));
        User admin = new User();
        admin.setId(7L);
        when(userMapper.selectList(any())).thenReturn(List.of(admin));

        service.auditWithdrawal(16L, true, "线上转账", null, null, 99L);

        // 只解冻实际存在的 60，缺口 40 记平台垫付，不能静默吞掉
        MerchantFundLedger ledger = captureLedger(MerchantFundLedger.PAYOUT_FAIL);
        assertEquals(0, new BigDecimal("60").compareTo(ledger.getAmount()));
        MerchantFundLedger advance = captureLedger(MerchantFundLedger.PLATFORM_ADVANCE);
        assertEquals(0, new BigDecimal("40").compareTo(advance.getAmount()));
        assertEquals("W202611050001", advance.getBizNo());
        // 余额按应退全额 100 退回：实际解冻 60 + 平台垫付 40，流水合计 = 实际退回金额
        assertEquals(0, new BigDecimal("100").compareTo(ledgerTotal("W202611050001")));
        ArgumentCaptor<LambdaUpdateWrapper> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(merchantMapper).update(any(), updateCaptor.capture());
        String sqlSet = updateCaptor.getValue().getSqlSet();
        assertTrue(sqlSet.contains("frozen_balance = frozen_balance - 60"), sqlSet);
        assertTrue(sqlSet.contains("balance = balance + 100"), sqlSet);
        assertTrue(updateCaptor.getValue().getSqlSegment().contains("frozen_balance >="),
                updateCaptor.getValue().getSqlSegment());
        // 回滚告警 + 缺口告警各一条，缺口金额必须如实为 40.00
        ArgumentCaptor<String> content = ArgumentCaptor.forClass(String.class);
        verify(notificationService, times(2)).create(any(), any(), any(), content.capture(), any(), any());
        assertTrue(content.getAllValues().stream().anyMatch(c -> c.contains("缺口 ¥40.00")),
                content.getAllValues().toString());
    }

    @Test
    @DisplayName("解冻条件更新返回 0 行：终止回滚并抛异常，不记账、不吞缺口")
    void onlineTransferFailureFrozenConcurrentChangeAborts() {
        ReflectionTestUtils.setField(service, "transferOnline", true);
        when(alipayGatewayService.enabled()).thenReturn(true);
        when(alipayGatewayService.certMode()).thenReturn(true);
        MerchantWithdrawal w = withdrawal(17L, "APPLIED", new BigDecimal("100"));
        when(withdrawalMapper.selectById(17L)).thenReturn(w);
        when(merchantMapper.selectById(1L)).thenReturn(
                merchant(new BigDecimal("400"), new BigDecimal("100"), "2088000000000001"));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        // 并发把冻结额改小，解冻条件更新影响 0 行
        when(merchantMapper.update(any(), any())).thenReturn(0);
        when(alipayGatewayService.transferToAlipay(any(), any(), any(), any(), any()))
                .thenReturn(new AlipayGatewayService.TransferResult(
                        false, null, null, "NO_PAYEE", "收款账户不存在"));
        User admin = new User();
        admin.setId(7L);
        when(userMapper.selectList(any())).thenReturn(List.of(admin));

        BizException ex = assertThrows(BizException.class,
                () -> service.auditWithdrawal(17L, true, "线上转账", null, null, 99L));

        assertTrue(ex.getMessage().contains("冻结额并发变更"), ex.getMessage());
        // 解冻未生效就不能记 PAYOUT_FAIL 流水，也不能把缺口当已退回
        verify(ledgerMapper, never()).insert(any(MerchantFundLedger.class));
        verify(notificationService, never()).create(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("线下打款时冻结扣减 0 行：不静默丢账，缺口全额记平台垫付，流水合计仍为实际出账 100")
    void offlinePaidFrozenDeductZeroRowsAlertsGap() {
        MerchantWithdrawal w = withdrawal(18L, "APPLIED", new BigDecimal("100"));
        when(withdrawalMapper.selectById(18L)).thenReturn(w);
        when(merchantMapper.selectById(1L)).thenReturn(merchant(new BigDecimal("500"), new BigDecimal("100"), null));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        // deductFrozen 的条件更新影响 0 行：按可扣额 0 处理并告警，不回滚已发生的线下出账
        when(merchantMapper.update(any(), any())).thenReturn(0);
        User admin = new User();
        admin.setId(7L);
        when(userMapper.selectList(any())).thenReturn(List.of(admin));

        service.auditWithdrawal(18L, true, "已线下打款", "B202611050001", null, 99L);

        // 冻结额实际未扣减：不能记 PAYOUT，缺口 100 全额记平台垫付
        assertNull(captureLedger(MerchantFundLedger.PAYOUT));
        MerchantFundLedger advance = captureLedger(MerchantFundLedger.PLATFORM_ADVANCE);
        assertEquals(0, new BigDecimal("100").compareTo(advance.getAmount()));
        assertEquals("W202611050001", advance.getBizNo());
        assertTrue(advance.getRemark().contains("平台垫付"), advance.getRemark());
        // 流水合计 = 实际出账金额 100
        assertEquals(0, new BigDecimal("100").compareTo(ledgerTotal("W202611050001")));
        ArgumentCaptor<String> content = ArgumentCaptor.forClass(String.class);
        verify(notificationService).create(any(), any(), any(), content.capture(), any(), any());
        assertTrue(content.getValue().contains("缺口 ¥100.00"), content.getValue());
    }

    @Test
    @DisplayName("线下打款部分缺口：实际扣冻结 60 记 PAYOUT，缺口 40 记 PLATFORM_ADVANCE，合计 100")
    void offlinePaidPartialGapLandsPlatformAdvance() {
        MerchantWithdrawal w = withdrawal(19L, "APPLIED", new BigDecimal("100"));
        when(withdrawalMapper.selectById(19L)).thenReturn(w);
        // 审核前置校验读到冻结 100；并发提走 40 后，扣减时只剩 60
        when(merchantMapper.selectById(1L)).thenReturn(
                merchant(new BigDecimal("500"), new BigDecimal("100"), null),
                merchant(new BigDecimal("500"), new BigDecimal("60"), null));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.update(any(), any())).thenReturn(1);
        User admin = new User();
        admin.setId(7L);
        when(userMapper.selectList(any())).thenReturn(List.of(admin));

        service.auditWithdrawal(19L, true, "已线下打款", "B202611050001", null, 99L);

        MerchantFundLedger payout = captureLedger(MerchantFundLedger.PAYOUT);
        assertEquals(0, new BigDecimal("60").compareTo(payout.getAmount()));
        MerchantFundLedger advance = captureLedger(MerchantFundLedger.PLATFORM_ADVANCE);
        assertEquals(0, new BigDecimal("40").compareTo(advance.getAmount()));
        assertEquals("W202611050001", advance.getBizNo());
        assertTrue(advance.getRemark().contains("平台垫付"), advance.getRemark());
        // 流水合计 = 实际出账金额 100（冻结 60 + 垫付 40）
        assertEquals(0, new BigDecimal("100").compareTo(ledgerTotal("W202611050001")));
        // 条件更新仍按实际可扣额扣减，不退回 GREATEST 抹平
        ArgumentCaptor<LambdaUpdateWrapper> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(merchantMapper).update(any(), updateCaptor.capture());
        assertTrue(updateCaptor.getValue().getSqlSet().contains("frozen_balance = frozen_balance - 60"),
                updateCaptor.getValue().getSqlSet());
        assertTrue(updateCaptor.getValue().getSqlSegment().contains("frozen_balance >="),
                updateCaptor.getValue().getSqlSegment());
        ArgumentCaptor<String> content = ArgumentCaptor.forClass(String.class);
        verify(notificationService).create(any(), any(), any(), content.capture(), any(), any());
        assertTrue(content.getValue().contains("缺口 ¥40.00"), content.getValue());
    }

    @Test
    @DisplayName("线下打款全额缺口：冻结额已为 0，PAYOUT 不落笔，100 全额记 PLATFORM_ADVANCE")
    void offlinePaidFullGapLandsPlatformAdvance() {
        MerchantWithdrawal w = withdrawal(20L, "APPLIED", new BigDecimal("100"));
        when(withdrawalMapper.selectById(20L)).thenReturn(w);
        // 前置校验时冻结 100，扣减时已被并发清空为 0，条件扣减无实际发生额
        when(merchantMapper.selectById(1L)).thenReturn(
                merchant(new BigDecimal("500"), new BigDecimal("100"), null),
                merchant(new BigDecimal("500"), BigDecimal.ZERO, null));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.update(any(), any())).thenReturn(1);
        User admin = new User();
        admin.setId(7L);
        when(userMapper.selectList(any())).thenReturn(List.of(admin));

        service.auditWithdrawal(20L, true, "已线下打款", "B202611050001", null, 99L);

        assertNull(captureLedger(MerchantFundLedger.PAYOUT));
        MerchantFundLedger advance = captureLedger(MerchantFundLedger.PLATFORM_ADVANCE);
        assertEquals(0, new BigDecimal("100").compareTo(advance.getAmount()));
        assertEquals(0, new BigDecimal("100").compareTo(ledgerTotal("W202611050001")));
        verify(merchantMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("审核驳回部分缺口：UNFREEZE 按实际冻结 60 记账，缺口 40 记 PLATFORM_ADVANCE，余额退足 100")
    void rejectWithdrawalPartialGapLandsPlatformAdvance() {
        MerchantWithdrawal w = withdrawal(21L, "APPLIED", new BigDecimal("100"));
        when(withdrawalMapper.selectById(21L)).thenReturn(w);
        when(merchantMapper.selectById(1L)).thenReturn(
                merchant(new BigDecimal("400"), new BigDecimal("60"), null));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.update(any(), any())).thenReturn(1);
        User admin = new User();
        admin.setId(7L);
        when(userMapper.selectList(any())).thenReturn(List.of(admin));

        service.auditWithdrawal(21L, false, "驳回", null, null, 99L);

        MerchantFundLedger unfreeze = captureLedger(MerchantFundLedger.UNFREEZE);
        assertEquals(0, new BigDecimal("60").compareTo(unfreeze.getAmount()));
        MerchantFundLedger advance = captureLedger(MerchantFundLedger.PLATFORM_ADVANCE);
        assertEquals(0, new BigDecimal("40").compareTo(advance.getAmount()));
        assertEquals(0, new BigDecimal("100").compareTo(ledgerTotal("W202611050001")));
        // 余额按全额退回，冻结只扣实际存在的 60
        ArgumentCaptor<LambdaUpdateWrapper> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(merchantMapper).update(any(), updateCaptor.capture());
        String sqlSet = updateCaptor.getValue().getSqlSet();
        assertTrue(sqlSet.contains("frozen_balance = frozen_balance - 60"), sqlSet);
        assertTrue(sqlSet.contains("balance = balance + 100"), sqlSet);
    }

    @Test
    @DisplayName("线上查单成功部分缺口：PAYOUT 60 + PLATFORM_ADVANCE 40 = 实际出账 100")
    void completePaidPartialGapLandsPlatformAdvance() {
        MerchantWithdrawal w = withdrawal(22L, "PROCESSING", new BigDecimal("100"));
        w.setChannel("ALIPAY_TRANSFER");
        w.setChannelOrderId("2026110500004");
        when(withdrawalMapper.selectList(any())).thenReturn(List.of(w));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.selectById(1L)).thenReturn(
                merchant(new BigDecimal("400"), new BigDecimal("60"), "2088000000000001"));
        when(alipayGatewayService.queryTransfer(any(), any()))
                .thenReturn(new AlipayGatewayService.TransferQueryResult(
                        true, "SUCCESS", "2026110500004", null, null, null));

        assertEquals(1, service.confirmProcessingWithdrawals(50));

        MerchantFundLedger payout = captureLedger(MerchantFundLedger.PAYOUT);
        assertEquals(0, new BigDecimal("60").compareTo(payout.getAmount()));
        MerchantFundLedger advance = captureLedger(MerchantFundLedger.PLATFORM_ADVANCE);
        assertEquals(0, new BigDecimal("40").compareTo(advance.getAmount()));
        assertEquals(0, new BigDecimal("100").compareTo(ledgerTotal("W202611050001")));
        ArgumentCaptor<LambdaUpdateWrapper> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(merchantMapper).update(any(), updateCaptor.capture());
        assertTrue(updateCaptor.getValue().getSqlSet().contains("frozen_balance = frozen_balance - 60"),
                updateCaptor.getValue().getSqlSet());
    }

    @Test
    @DisplayName("线上查单成功全额缺口：PAYOUT 不落笔，100 全额记 PLATFORM_ADVANCE")
    void completePaidFullGapLandsPlatformAdvance() {
        MerchantWithdrawal w = withdrawal(23L, "PROCESSING", new BigDecimal("100"));
        w.setChannel("ALIPAY_TRANSFER");
        w.setChannelOrderId("2026110500005");
        when(withdrawalMapper.selectList(any())).thenReturn(List.of(w));
        when(withdrawalMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.update(any(), any())).thenReturn(1);
        when(merchantMapper.selectById(1L)).thenReturn(
                merchant(new BigDecimal("400"), BigDecimal.ZERO, "2088000000000001"));
        when(alipayGatewayService.queryTransfer(any(), any()))
                .thenReturn(new AlipayGatewayService.TransferQueryResult(
                        true, "SUCCESS", "2026110500005", null, null, null));

        assertEquals(1, service.confirmProcessingWithdrawals(50));

        assertEquals(null, captureLedger(MerchantFundLedger.PAYOUT));
        MerchantFundLedger advance = captureLedger(MerchantFundLedger.PLATFORM_ADVANCE);
        assertEquals(0, new BigDecimal("100").compareTo(advance.getAmount()));
        assertEquals(0, new BigDecimal("100").compareTo(ledgerTotal("W202611050001")));
        verify(merchantMapper, never()).update(any(), any());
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
        // 首次确认时冻结额足够，deductFrozen 条件更新命中 1 行
        when(merchantMapper.update(any(), any())).thenReturn(1);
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
    @DisplayName("退款冲回余额不足：实际冲回记 REVERSE，差额记 PLATFORM_ADVANCE，佣金等比例冲回")
    void reverseOnRefundRecordsPlatformAdvance() {
        MerchantSettlement settle = new MerchantSettlement();
        settle.setOrderNo("O20261105001");
        settle.setType("SETTLE");
        settle.setAmount(new BigDecimal("95.00"));
        settle.setCommission(new BigDecimal("5.00"));
        when(settlementMapper.selectList(any())).thenReturn(List.of(settle));
        when(merchantMapper.selectById(1L)).thenReturn(merchant(new BigDecimal("10"), BigDecimal.ZERO, null));
        when(merchantMapper.update(any(), any())).thenReturn(1);

        service.reverseOnRefund(1L, "O20261105001", new BigDecimal("30"), "R20261105001");

        ArgumentCaptor<MerchantFundLedger> captor = ArgumentCaptor.forClass(MerchantFundLedger.class);
        verify(ledgerMapper, times(2)).insert(captor.capture());
        MerchantFundLedger reverse = captor.getAllValues().stream()
                .filter(l -> MerchantFundLedger.REVERSE.equals(l.getBizType())).findFirst().orElseThrow();
        MerchantFundLedger advance = captor.getAllValues().stream()
                .filter(l -> MerchantFundLedger.PLATFORM_ADVANCE.equals(l.getBizType())).findFirst().orElseThrow();
        // 退款 30 按 5% 冲回佣金 1.50，商家实退 28.50：余额 10 全扣，差额 18.50 平台垫付
        assertEquals(0, new BigDecimal("10").compareTo(reverse.getAmount()));
        assertEquals(0, new BigDecimal("18.50").compareTo(advance.getAmount()));
        assertEquals("R20261105001", advance.getBizNo());
        // 冲回行：amount=-28.50、commission=-1.50，保证「结算冲回 + 佣金冲回 = 实际退款额」
        ArgumentCaptor<MerchantSettlement> rowCaptor = ArgumentCaptor.forClass(MerchantSettlement.class);
        verify(settlementMapper).insert(rowCaptor.capture());
        assertEquals(0, new BigDecimal("-28.50").compareTo(rowCaptor.getValue().getAmount()));
        assertEquals(0, new BigDecimal("-1.50").compareTo(rowCaptor.getValue().getCommission()));
    }

    @Test
    @DisplayName("退款冲回：累计佣金冲回不超过该单已计入佣金，重复退款不超冲")
    void reverseOnRefundNeverOverReversesCommission() {
        MerchantSettlement settle = new MerchantSettlement();
        settle.setOrderNo("O20261105002");
        settle.setType("SETTLE");
        settle.setAmount(new BigDecimal("95.00"));
        settle.setCommission(new BigDecimal("5.00"));
        MerchantSettlement first = new MerchantSettlement();
        first.setType("REFUND_BACK");
        first.setCommission(new BigDecimal("-5.00"));
        when(settlementMapper.selectList(any())).thenReturn(List.of(settle, first));
        when(merchantMapper.selectById(1L)).thenReturn(merchant(new BigDecimal("100"), BigDecimal.ZERO, null));
        when(merchantMapper.update(any(), any())).thenReturn(1);

        service.reverseOnRefund(1L, "O20261105002", new BigDecimal("10"), "R20261105002");

        ArgumentCaptor<MerchantSettlement> rowCaptor = ArgumentCaptor.forClass(MerchantSettlement.class);
        verify(settlementMapper).insert(rowCaptor.capture());
        // 佣金已全部冲回：本次不再冲佣金，退款额全额退回商家
        assertEquals(0, BigDecimal.ZERO.compareTo(rowCaptor.getValue().getCommission()));
        assertEquals(0, new BigDecimal("-10.00").compareTo(rowCaptor.getValue().getAmount()));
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

    @Test
    @DisplayName("结算口径：售后赔付从商家结算额中扣减（实付 100 − 赔付 20 → 入账 76）")
    void settleOrderDeductsCompensation() {
        Order order = new Order();
        order.setId(1001L);
        order.setOrderNo("O20261105101");
        order.setMerchantId(1L);
        order.setStatus("COMPLETED");
        order.setPayAmount(new BigDecimal("100.00"));
        order.setPartialRefundAmount(BigDecimal.ZERO);
        when(merchantMapper.selectById(1L)).thenReturn(merchant(BigDecimal.ZERO, BigDecimal.ZERO, null));

        Payment comp = new Payment();
        comp.setPayNo("COMP20261105101");
        comp.setOrderId(1001L);
        comp.setRefundAmount(new BigDecimal("20.00"));
        when(paymentMapper.selectList(any())).thenReturn(List.of(comp));

        service.settleOrder(order);

        ArgumentCaptor<MerchantSettlement> captor = ArgumentCaptor.forClass(MerchantSettlement.class);
        verify(settlementMapper).insert(captor.capture());
        // 净结算额 100 − 20 = 80，佣金 4.00，商家入账 76.00（不能按 100 结算后只记平台支出）
        assertEquals(0, new BigDecimal("76.00").compareTo(captor.getValue().getAmount()));
        assertEquals(0, new BigDecimal("4.00").compareTo(captor.getValue().getCommission()));
        assertTrue(captor.getValue().getRemark().contains("赔付"), captor.getValue().getRemark());
    }

    @Test
    @DisplayName("赔付冲回：已结算订单按赔付额扣减商家结算，幂等键用赔付单号")
    void reverseOnCompensationDeductsSettledOrder() {
        MerchantSettlement settle = new MerchantSettlement();
        settle.setOrderNo("O20261105102");
        settle.setType("SETTLE");
        settle.setAmount(new BigDecimal("95.00"));
        settle.setCommission(new BigDecimal("5.00"));
        when(settlementMapper.selectList(any())).thenReturn(List.of(settle));
        when(merchantMapper.selectById(1L))
                .thenReturn(merchant(new BigDecimal("50"), BigDecimal.ZERO, null));
        when(merchantMapper.update(any(), any())).thenReturn(1);

        service.reverseOnCompensation(1L, "O20261105102", new BigDecimal("20"),
                "COMP20261105102");

        ArgumentCaptor<MerchantSettlement> rowCaptor = ArgumentCaptor.forClass(MerchantSettlement.class);
        verify(settlementMapper).insert(rowCaptor.capture());
        assertEquals("COMP20261105102", rowCaptor.getValue().getRefundNo());
        // 赔付 20 按 5% 冲回佣金 1.00，商家结算冲回 19.00
        assertEquals(0, new BigDecimal("-19.00").compareTo(rowCaptor.getValue().getAmount()));
        assertEquals(0, new BigDecimal("-1.00").compareTo(rowCaptor.getValue().getCommission()));
        MerchantFundLedger ledger = captureLedger(MerchantFundLedger.REVERSE);
        assertEquals(0, new BigDecimal("19.00").compareTo(ledger.getAmount()));
    }

    @Test
    @DisplayName("赔付发生在结算之前：由 settleOrder 扣减，冲回时不再二次扣减")
    void reverseOnCompensationNoopBeforeSettlement() {
        when(settlementMapper.selectList(any())).thenReturn(Collections.emptyList());

        service.reverseOnCompensation(1L, "O20261105103", new BigDecimal("20"),
                "COMP20261105103");

        verify(settlementMapper, never()).insert(any(MerchantSettlement.class));
        verify(ledgerMapper, never()).insert(any(MerchantFundLedger.class));
    }

    @Test
    @DisplayName("整单退款：佣金全额冲回（结算佣金 5.00 全部冲回，结算款冲回 95.00）")
    void reverseOnRefundFullRefundReversesAllCommission() {
        MerchantSettlement settle = new MerchantSettlement();
        settle.setOrderNo("O20261105104");
        settle.setType("SETTLE");
        settle.setAmount(new BigDecimal("95.00"));
        settle.setCommission(new BigDecimal("5.00"));
        when(settlementMapper.selectList(any())).thenReturn(List.of(settle));
        when(merchantMapper.selectById(1L)).thenReturn(merchant(BigDecimal.ZERO, BigDecimal.ZERO, null));
        when(merchantMapper.update(any(), any())).thenReturn(1);

        service.reverseOnRefund(1L, "O20261105104", new BigDecimal("100"), "R20261105104");

        ArgumentCaptor<MerchantSettlement> rowCaptor = ArgumentCaptor.forClass(MerchantSettlement.class);
        verify(settlementMapper).insert(rowCaptor.capture());
        // 整单退款 100 全额冲回：佣金 5.00 全部冲回，商家结算款冲回 95.00
        assertEquals(0, new BigDecimal("-95.00").compareTo(rowCaptor.getValue().getAmount()));
        assertEquals(0, new BigDecimal("-5.00").compareTo(rowCaptor.getValue().getCommission()));
        // 余额 0（已提现）：95.00 全额记平台垫付
        MerchantFundLedger advance = captureLedger(MerchantFundLedger.PLATFORM_ADVANCE);
        assertEquals(0, new BigDecimal("95.00").compareTo(advance.getAmount()));
        assertEquals("R20261105104", advance.getBizNo());
    }
}
