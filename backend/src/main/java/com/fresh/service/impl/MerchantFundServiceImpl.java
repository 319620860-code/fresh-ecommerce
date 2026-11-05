package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.MerchantFundVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.MerchantFundLedger;
import com.fresh.entity.MerchantSettlement;
import com.fresh.entity.MerchantWithdrawal;
import com.fresh.entity.Order;
import com.fresh.entity.User;
import com.fresh.mapper.MerchantFundLedgerMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.MerchantSettlementMapper;
import com.fresh.mapper.MerchantWithdrawalMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.AlipayGatewayService;
import com.fresh.service.MerchantFundService;
import com.fresh.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 商家资金服务实现（P3-2 结算 / 提现）。
 *
 * <p>提现线上转账采用「先落受理意图、再调渠道、最后查单确认」三段式：
 * 渠道调用不放在数据库事务里，避免长事务与远端超时把本地事务拖死；
 * 超时/网络异常只退避重试，绝不在结果未知时判失败。</p>
 */
@Service
public class MerchantFundServiceImpl implements MerchantFundService {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(MerchantFundServiceImpl.class);

    private static final BigDecimal MIN_AMOUNT = new BigDecimal("0.01");

    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private MerchantSettlementMapper settlementMapper;
    @Autowired
    private MerchantWithdrawalMapper withdrawalMapper;
    @Autowired
    private MerchantFundLedgerMapper ledgerMapper;
    @Autowired
    private AlipayGatewayService alipayGatewayService;
    @Autowired
    private NotificationService notificationService;
    @Autowired
    private UserMapper userMapper;

    private final TransactionTemplate tx;

    public MerchantFundServiceImpl(PlatformTransactionManager transactionManager) {
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** 平台佣金率（默认 5%，可用 SETTLEMENT_COMMISSION_RATE 覆盖） */
    @Value("${settlement.commission-rate:0.05}")
    private BigDecimal commissionRate;

    /** 商家提现是否走支付宝线上实时转账（默认关）。
     *  「单笔转账到支付宝账户」产品要求非个人认证（营业执照），个人账号调用必报
     *  isv.insufficient-isv-permissions，因此默认走线下打款 + 人工登记流水号。 */
    @Value("${alipay.transfer-online:false}")
    private boolean transferOnline;

    /** 单笔提现上限（元，<=0 不限制） */
    @Value("${withdraw.single-max:50000}")
    private BigDecimal singleMax;

    /** 单日累计提现上限（元，<=0 不限制；含审核中/受理中/已打款） */
    @Value("${withdraw.daily-max:100000}")
    private BigDecimal dailyMax;

    /** 单日提现次数上限（<=0 不限制） */
    @Value("${withdraw.daily-count:3}")
    private int dailyCount;

    /** 收款账号变更冷却期（小时，<=0 不限制） */
    @Value("${withdraw.account-cooldown-hours:24}")
    private long accountCooldownHours;

    /** 转账结果确认退避上限（分钟） */
    @Value("${withdraw.retry-max-minutes:60}")
    private int retryMaxMinutes;

    @Override
    @Transactional
    public void settleOrder(Order order) {
        if (order == null || order.getMerchantId() == null || order.getOrderNo() == null) {
            return;
        }
        // 只结算「已完成」订单：未确认收货前资金仍在平台担保中
        if (!"COMPLETED".equals(order.getStatus())) {
            return;
        }
        Merchant merchant = merchantMapper.selectById(order.getMerchantId());
        if (merchant == null) {
            return;
        }
        BigDecimal net = nz(order.getPayAmount()).subtract(nz(order.getPartialRefundAmount()));
        if (net.signum() <= 0) {
            return;
        }
        BigDecimal commission = net.multiply(commissionRate).setScale(2, RoundingMode.HALF_UP);
        BigDecimal settle = net.subtract(commission);
        if (settle.signum() <= 0) {
            return;
        }
        MerchantSettlement record = new MerchantSettlement();
        record.setMerchantId(order.getMerchantId());
        record.setOrderNo(order.getOrderNo());
        record.setType("SETTLE");
        // 结算行固定空串（不是 NULL）：唯一键 (order_no,type,refund_no) 才能对 SETTLE 生效
        record.setRefundNo("");
        record.setAmount(settle);
        record.setCommission(commission);
        // 展示用快照：并发入账时可能与真实余额有极小偏差，但不影响余额本身的正确性
        record.setBalanceAfter(nz(merchant.getBalance()).add(settle));
        record.setRemark("订单确认收货结算（实付 ¥" + net.toPlainString()
                + "，佣金 " + commissionRate.multiply(BigDecimal.valueOf(100)).stripTrailingZeros().toPlainString() + "%）");
        try {
            // 幂等闸门：先插流水再动余额——插失败说明已结算过，直接返回不加钱
            settlementMapper.insert(record);
        } catch (DuplicateKeyException e) {
            return;
        }
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, order.getMerchantId())
                .setSql("balance = balance + " + settle.toPlainString()));
    }

    @Override
    @Transactional
    public void reverseOnRefund(Long merchantId, String orderNo, BigDecimal amount, String refundNo) {
        if (merchantId == null || orderNo == null || amount == null || amount.signum() <= 0) {
            return;
        }
        // 未结算的订单退款无需冲回（钱还没到商家账上）
        Long settled = settlementMapper.selectCount(new LambdaQueryWrapper<MerchantSettlement>()
                .eq(MerchantSettlement::getOrderNo, orderNo)
                .eq(MerchantSettlement::getType, "SETTLE"));
        if (settled == null || settled == 0) {
            return;
        }
        BigDecimal back = amount.multiply(BigDecimal.ONE.subtract(commissionRate))
                .setScale(2, RoundingMode.HALF_UP);
        if (back.signum() <= 0) {
            return;
        }
        Merchant merchant = merchantMapper.selectById(merchantId);
        if (merchant == null) {
            return;
        }
        MerchantSettlement record = new MerchantSettlement();
        record.setMerchantId(merchantId);
        record.setOrderNo(orderNo);
        record.setType("REFUND_BACK");
        record.setRefundNo(refundNo == null || refundNo.isBlank() ? orderNo : refundNo);
        record.setAmount(back.negate());
        record.setCommission(BigDecimal.ZERO);
        record.setBalanceAfter(nz(merchant.getBalance()).subtract(back).max(BigDecimal.ZERO));
        record.setRemark("退款冲回（按同比例扣减结算款）");
        try {
            settlementMapper.insert(record);
        } catch (DuplicateKeyException e) {
            return;
        }
        // 冲回前先算实际可扣金额：余额已被提走的部分记为平台垫付，便于后续对账识别
        BigDecimal balance = nz(merchant.getBalance());
        BigDecimal recovered = balance.min(back);
        BigDecimal shortfall = back.subtract(recovered);
        // GREATEST 兜底：极端情况下（已提现）余额不会被冲成负数
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, merchantId)
                .setSql("balance = GREATEST(balance - " + back.toPlainString() + ", 0)"));
        String ledgerKey = record.getRefundNo();
        if (recovered.signum() > 0) {
            recordLedger(merchantId, MerchantFundLedger.REVERSE, ledgerKey, recovered,
                    "退款冲回：订单 " + orderNo + "，按同比例扣减结算款");
        }
        if (shortfall.signum() > 0) {
            recordLedger(merchantId, MerchantFundLedger.PLATFORM_ADVANCE, ledgerKey, shortfall,
                    "退款冲回余额不足，平台垫付 ¥" + shortfall.toPlainString() + "（订单 " + orderNo + "）");
            log.warn("退款冲回余额不足，记平台垫付 merchantId={} orderNo={} refundNo={} shortfall={}",
                    merchantId, orderNo, record.getRefundNo(), shortfall.toPlainString());
        }
    }

    @Override
    public MerchantFundVO overview(Long merchantId) {
        Merchant merchant = merchantMapper.selectById(merchantId);
        if (merchant == null) {
            throw new BizException("商家不存在");
        }
        MerchantFundVO vo = new MerchantFundVO();
        vo.setMerchantId(merchantId);
        vo.setShopName(merchant.getShopName());
        vo.setBalance(nz(merchant.getBalance()));
        vo.setFrozenBalance(nz(merchant.getFrozenBalance()));
        vo.setCommissionRate(commissionRate);
        vo.setWithdrawAccount(merchant.getWithdrawAccount());
        BigDecimal settled = BigDecimal.ZERO;
        BigDecimal commission = BigDecimal.ZERO;
        for (MerchantSettlement s : settlementMapper.selectList(
                new LambdaQueryWrapper<MerchantSettlement>()
                        .eq(MerchantSettlement::getMerchantId, merchantId))) {
            settled = settled.add(nz(s.getAmount()));
            commission = commission.add(nz(s.getCommission()));
        }
        vo.setTotalSettled(settled);
        vo.setTotalCommission(commission);
        BigDecimal withdrawn = BigDecimal.ZERO;
        for (MerchantWithdrawal w : withdrawalMapper.selectList(
                new LambdaQueryWrapper<MerchantWithdrawal>()
                        .eq(MerchantWithdrawal::getMerchantId, merchantId)
                        .eq(MerchantWithdrawal::getStatus, "PAID"))) {
            withdrawn = withdrawn.add(nz(w.getAmount()));
        }
        vo.setTotalWithdrawn(withdrawn);
        return vo;
    }

    @Override
    public List<MerchantSettlement> settlements(Long merchantId, int limit) {
        return settlementMapper.selectList(new LambdaQueryWrapper<MerchantSettlement>()
                .eq(MerchantSettlement::getMerchantId, merchantId)
                .orderByDesc(MerchantSettlement::getId)
                .last("limit " + Math.max(1, Math.min(limit, 200))));
    }

    @Override
    @Transactional
    public MerchantWithdrawal applyWithdrawal(Long merchantId, BigDecimal amount, String remark) {
        if (amount == null || amount.compareTo(MIN_AMOUNT) < 0) {
            throw new BizException("提现金额至少 0.01 元");
        }
        checkWithdrawLimits(merchantId, amount);
        // 原子扣减：where balance >= amount 保证并发下不会超额提现
        int rows = merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, merchantId)
                .ge(Merchant::getBalance, amount)
                .setSql("balance = balance - " + amount.toPlainString()
                        + ", frozen_balance = frozen_balance + " + amount.toPlainString()));
        if (rows == 0) {
            throw new BizException("可提现余额不足（当前 ¥"
                    + nz(merchantMapper.selectById(merchantId).getBalance()).toPlainString() + "）");
        }
        MerchantWithdrawal w = new MerchantWithdrawal();
        w.setWithdrawalNo("W" + new java.text.SimpleDateFormat("yyyyMMddHHmmss")
                .format(new java.util.Date())
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 8).toUpperCase());
        w.setMerchantId(merchantId);
        w.setAmount(amount);
        w.setStatus("APPLIED");
        w.setRemark(remark);
        w.setApplyTime(LocalDateTime.now());
        w.setChannel("OFFLINE");
        w.setRetryCount(0);
        w.setVersion(0);
        withdrawalMapper.insert(w);
        recordLedger(merchantId, MerchantFundLedger.FREEZE, w.getWithdrawalNo(), amount,
                "提现申请冻结：余额转入冻结额");
        return w;
    }

    private void checkWithdrawLimits(Long merchantId, BigDecimal amount) {
        if (singleMax != null && singleMax.signum() > 0 && amount.compareTo(singleMax) > 0) {
            throw new BizException("单笔提现不能超过 ¥" + singleMax.stripTrailingZeros().toPlainString());
        }
        if ((dailyMax != null && dailyMax.signum() > 0) || dailyCount > 0) {
            LocalDateTime dayStart = LocalDate.now().atStartOfDay();
            // 额度口径：只统计占用了额度的单（审核中/受理中/已打款），
            // 已驳回/转账失败的单资金已退回，不计入，允许当天重新申请
            List<MerchantWithdrawal> todayList = withdrawalMapper.selectList(
                    new LambdaQueryWrapper<MerchantWithdrawal>()
                            .eq(MerchantWithdrawal::getMerchantId, merchantId)
                            .ge(MerchantWithdrawal::getApplyTime, dayStart)
                            .in(MerchantWithdrawal::getStatus, Arrays.asList("APPLIED", "PROCESSING", "PAID")));
            BigDecimal todayAmount = BigDecimal.ZERO;
            for (MerchantWithdrawal w : todayList) {
                todayAmount = todayAmount.add(nz(w.getAmount()));
            }
            if (dailyMax != null && dailyMax.signum() > 0
                    && todayAmount.add(amount).compareTo(dailyMax) > 0) {
                throw new BizException("单日累计提现不能超过 ¥" + dailyMax.stripTrailingZeros().toPlainString()
                        + "（今日已申请 ¥" + todayAmount.toPlainString() + "）");
            }
            if (dailyCount > 0 && todayList.size() >= dailyCount) {
                throw new BizException("单日提现次数不能超过 " + dailyCount + " 次");
            }
        }
    }

    @Override
    public List<MerchantWithdrawal> withdrawals(Long merchantId) {
        return withdrawalMapper.selectList(new LambdaQueryWrapper<MerchantWithdrawal>()
                .eq(MerchantWithdrawal::getMerchantId, merchantId)
                .orderByDesc(MerchantWithdrawal::getId)
                .last("limit 100"));
    }

    @Override
    public List<MerchantWithdrawal> listWithdrawals(String status) {
        LambdaQueryWrapper<MerchantWithdrawal> q = new LambdaQueryWrapper<MerchantWithdrawal>()
                .orderByDesc(MerchantWithdrawal::getId)
                .last("limit 200");
        if (status != null && !status.isBlank()) {
            q.eq(MerchantWithdrawal::getStatus, status);
        }
        List<MerchantWithdrawal> list = withdrawalMapper.selectList(q);
        // 管理端打款展示收款账户快照（商家端列表同样带出，便于商家核对）
        for (MerchantWithdrawal w : list) {
            Merchant m = merchantMapper.selectById(w.getMerchantId());
            if (m != null) {
                w.setPayeeAccount(m.getWithdrawAccount());
            }
        }
        return list;
    }

    @Override
    public void auditWithdrawal(Long withdrawalId, boolean approve, String remark,
                                String bankSerialNo, String receiptUrl, Long auditorId) {
        MerchantWithdrawal w = withdrawalMapper.selectById(withdrawalId);
        if (w == null) {
            throw new BizException("提现申请不存在");
        }
        if (!"APPLIED".equals(w.getStatus())) {
            throw new BizException("该提现申请已处理，请勿重复操作");
        }
        String memo = remark == null || remark.isBlank() ? null : remark.trim();

        if (!approve) {
            tx.executeWithoutResult(s -> rejectWithdrawal(w, memo, auditorId));
            return;
        }

        Merchant merchant = merchantMapper.selectById(w.getMerchantId());
        String payeeAccount = merchant == null ? null : merchant.getWithdrawAccount();
        String serial = bankSerialNo == null || bankSerialNo.isBlank() ? null : bankSerialNo.trim();
        // 打款通道优先级：
        // 1) 管理员显式给了银行流水号(≥6位) → 线下打款，强制线下（可绕开转账权限问题）
        // 2) 转账开关打开 + 证书就绪 + 商家设了收款支付宝账号 → 线上单笔转账
        // 3) 其余 → 线下打款，必须登记流水号
        // 线上转账默认关闭：资金类接口对个人认证账号不可签约（需营业执照）。
        boolean manualSerial = serial != null && serial.length() >= 6;
        boolean online = !manualSerial && transferOnline && alipayGatewayService.enabled()
                && alipayGatewayService.certMode()
                && payeeAccount != null && !payeeAccount.isBlank();

        if (online) {
            // 第一段：先落「受理中」意图（渠道调用绝不在事务内）
            tx.executeWithoutResult(s -> startProcessing(w, auditorId, memo));
            // 第二段：调渠道（幂等 out_biz_no = 提现单号）
            AlipayGatewayService.TransferResult tr = transfer(w);
            if (!tr.success()) {
                if (isAmbiguous(tr.subCode())) {
                    // 结果未知：先查单，查到终态才落库，否则保持受理中并退避
                    AlipayGatewayService.TransferQueryResult q = query(w, null);
                    applyQueryResult(w, q, null, auditorId);
                    return;
                }
                failWithdrawal(w, tr.subCode(), tr.subMsg(), auditorId);
                return;
            }
            // 记录渠道受理结果（order_id/状态），第三段查单确认
            withdrawalMapper.update(null, new LambdaUpdateWrapper<MerchantWithdrawal>()
                    .eq(MerchantWithdrawal::getId, w.getId())
                    .eq(MerchantWithdrawal::getStatus, "PROCESSING")
                    .set(MerchantWithdrawal::getChannelOrderId, tr.orderId())
                    .set(MerchantWithdrawal::getChannelStatus, tr.status() == null ? "UNKNOWN" : tr.status()));
            AlipayGatewayService.TransferQueryResult q = query(w, tr.orderId());
            applyQueryResult(w, q, tr.orderId(), auditorId);
            return;
        }

        if (serial == null || serial.length() < 6) {
            // 线下打款模式：必须有可核对的流水号
            throw new BizException("请填写打款流水号（至少 6 位）后确认打款"
                    + (transferOnline ? "" : "；当前为线下打款模式（线上转账需账号具备「转账到支付宝账户」产品权限）"));
        }
        tx.executeWithoutResult(s -> markOfflinePaid(w, serial, receiptUrl, memo, auditorId));
    }

    /** 审核通过但走线下：直接 PAID，扣冻结 + PAYOUT 流水（同一事务）。 */
    private void markOfflinePaid(MerchantWithdrawal w, String serial, String receiptUrl,
                                 String memo, Long auditorId) {
        LocalDateTime now = LocalDateTime.now();
        int rows = withdrawalMapper.update(null, new LambdaUpdateWrapper<MerchantWithdrawal>()
                .eq(MerchantWithdrawal::getId, w.getId())
                .eq(MerchantWithdrawal::getStatus, "APPLIED")
                .set(MerchantWithdrawal::getStatus, "PAID")
                .set(MerchantWithdrawal::getChannel, "OFFLINE")
                .set(MerchantWithdrawal::getChannelStatus, "MANUAL")
                .set(MerchantWithdrawal::getBankSerialNo, serial)
                .set(MerchantWithdrawal::getReceiptUrl,
                        receiptUrl == null || receiptUrl.isBlank() ? null : receiptUrl.trim())
                .set(MerchantWithdrawal::getAuditRemark,
                        memo == null ? "审核通过，线下打款" : memo)
                .set(MerchantWithdrawal::getAuditTime, now)
                .set(MerchantWithdrawal::getAuditorId, auditorId)
                .set(MerchantWithdrawal::getPaidAt, now)
                .set(MerchantWithdrawal::getConfirmTime, now)
                .set(MerchantWithdrawal::getFailReason, null)
                .setSql("version = version + 1"));
        if (rows == 0) {
            throw new BizException("提现状态已变更，请刷新后重试");
        }
        // 打款：冻结额扣除（线下打款视为打款登记即出账）
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, w.getMerchantId())
                .setSql("frozen_balance = GREATEST(frozen_balance - " + nz(w.getAmount()).toPlainString() + ", 0)"));
        recordLedger(w.getMerchantId(), MerchantFundLedger.PAYOUT, w.getWithdrawalNo(), w.getAmount(),
                "线下打款出账，流水号 " + serial);
    }

    /** 审核驳回：REJECTED + 解冻退回余额 + UNFREEZE 流水（同一事务）。 */
    private void rejectWithdrawal(MerchantWithdrawal w, String memo, Long auditorId) {
        LocalDateTime now = LocalDateTime.now();
        int rows = withdrawalMapper.update(null, new LambdaUpdateWrapper<MerchantWithdrawal>()
                .eq(MerchantWithdrawal::getId, w.getId())
                .eq(MerchantWithdrawal::getStatus, "APPLIED")
                .set(MerchantWithdrawal::getStatus, "REJECTED")
                .set(MerchantWithdrawal::getAuditRemark, memo == null ? "审核驳回" : memo)
                .set(MerchantWithdrawal::getAuditTime, now)
                .set(MerchantWithdrawal::getAuditorId, auditorId)
                .set(MerchantWithdrawal::getConfirmTime, now)
                .setSql("version = version + 1"));
        if (rows == 0) {
            throw new BizException("提现状态已变更，请刷新后重试");
        }
        unfreeze(w, MerchantFundLedger.UNFREEZE, "审核驳回，冻结额退回余额");
    }

    /** 线上转账：APPLIED → PROCESSING，落审核人与首次确认时间（同一事务）。 */
    private void startProcessing(MerchantWithdrawal w, Long auditorId, String memo) {
        LocalDateTime now = LocalDateTime.now();
        int rows = withdrawalMapper.update(null, new LambdaUpdateWrapper<MerchantWithdrawal>()
                .eq(MerchantWithdrawal::getId, w.getId())
                .eq(MerchantWithdrawal::getStatus, "APPLIED")
                .set(MerchantWithdrawal::getStatus, "PROCESSING")
                .set(MerchantWithdrawal::getChannel, "ALIPAY_TRANSFER")
                .set(MerchantWithdrawal::getChannelStatus, "INIT")
                .set(MerchantWithdrawal::getAuditRemark,
                        memo == null ? "审核通过，发起支付宝转账" : memo)
                .set(MerchantWithdrawal::getAuditTime, now)
                .set(MerchantWithdrawal::getAuditorId, auditorId)
                .set(MerchantWithdrawal::getRetryCount, 0)
                .set(MerchantWithdrawal::getNextRetryAt, now.plusMinutes(1))
                .set(MerchantWithdrawal::getFailReason, null)
                .setSql("version = version + 1"));
        if (rows == 0) {
            throw new BizException("提现状态已变更，请刷新后重试");
        }
    }

    /**
     * 查单确认：成功 → CAS PROCESSING→PAID + 扣冻结 + PAYOUT；失败 → CAS → FAILED
     * + 解冻 + PAYOUT_FAIL + 告警；结果未知 → 只写退避，保持 PROCESSING。
     */
    private void applyQueryResult(MerchantWithdrawal w, AlipayGatewayService.TransferQueryResult q,
                                  String orderId, Long auditorId) {
        if (q == null || !q.ok()) {
            backoff(w, "UNKNOWN", q == null ? "查询结果为空" : q.subMsg());
            return;
        }
        if (q.succeeded()) {
            String channelOrder = orderId != null && !orderId.isBlank() ? orderId : q.orderId();
            boolean done = Boolean.TRUE.equals(tx.execute(s -> completePaid(w, channelOrder, auditorId)));
            if (done) {
                log.info("提现转账确认成功 withdrawalNo={} orderId={}", w.getWithdrawalNo(), channelOrder);
            }
            return;
        }
        if (q.failed()) {
            String reason = q.failReason() != null && !q.failReason().isBlank()
                    ? q.failReason() : q.subMsg();
            failWithdrawal(w, "ALIPAY_FAIL", reason, auditorId);
            return;
        }
        backoff(w, q.status() == null ? "DEALING" : q.status(), null);
    }

    /** CAS PROCESSING→PAID + 扣冻结 + PAYOUT 流水（同一事务）。 */
    private Boolean completePaid(MerchantWithdrawal w, String channelOrderId, Long auditorId) {
        LocalDateTime now = LocalDateTime.now();
        int rows = withdrawalMapper.update(null, new LambdaUpdateWrapper<MerchantWithdrawal>()
                .eq(MerchantWithdrawal::getId, w.getId())
                .eq(MerchantWithdrawal::getStatus, "PROCESSING")
                .set(MerchantWithdrawal::getStatus, "PAID")
                .set(MerchantWithdrawal::getChannel, "ALIPAY_TRANSFER")
                .set(MerchantWithdrawal::getChannelStatus, "SUCCESS")
                .set(channelOrderId != null && !channelOrderId.isBlank(),
                        MerchantWithdrawal::getChannelOrderId, channelOrderId)
                .set(channelOrderId != null && !channelOrderId.isBlank(),
                        MerchantWithdrawal::getBankSerialNo, channelOrderId)
                .set(MerchantWithdrawal::getConfirmTime, now)
                .set(MerchantWithdrawal::getPaidAt, now)
                .set(MerchantWithdrawal::getFailReason, null)
                .set(MerchantWithdrawal::getNextRetryAt, null)
                .set(MerchantWithdrawal::getAuditRemark,
                        "支付宝转账成功，单号 " + (channelOrderId == null ? "-" : channelOrderId))
                .set(auditorId != null, MerchantWithdrawal::getAuditorId, auditorId)
                .setSql("version = version + 1"));
        if (rows == 0) {
            // 已被并发确认（或状态已非 PROCESSING），不重复扣冻结/记账
            return Boolean.FALSE;
        }
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, w.getMerchantId())
                .setSql("frozen_balance = GREATEST(frozen_balance - " + nz(w.getAmount()).toPlainString() + ", 0)"));
        recordLedger(w.getMerchantId(), MerchantFundLedger.PAYOUT, w.getWithdrawalNo(), w.getAmount(),
                "支付宝转账出账，单号 " + channelOrderId);
        return Boolean.TRUE;
    }

    /** 渠道明确失败：CAS PROCESSING→FAILED + 解冻退回余额 + PAYOUT_FAIL 流水 + 管理员告警。 */
    private void failWithdrawal(MerchantWithdrawal w, String code, String msg, Long auditorId) {
        String reason = truncate((code == null ? "UNKNOWN" : code)
                + (msg == null || msg.isBlank() ? "" : " - " + msg), 255);
        LocalDateTime now = LocalDateTime.now();
        Boolean changed = tx.execute(s -> {
            int rows = withdrawalMapper.update(null, new LambdaUpdateWrapper<MerchantWithdrawal>()
                    .eq(MerchantWithdrawal::getId, w.getId())
                    .eq(MerchantWithdrawal::getStatus, "PROCESSING")
                    .set(MerchantWithdrawal::getStatus, "FAILED")
                    .set(MerchantWithdrawal::getChannelStatus, "FAIL")
                    .set(MerchantWithdrawal::getFailReason, reason)
                    .set(MerchantWithdrawal::getConfirmTime, now)
                    .set(MerchantWithdrawal::getNextRetryAt, null)
                    .set(auditorId != null, MerchantWithdrawal::getAuditorId, auditorId)
                    .setSql("version = version + 1"));
            if (rows == 0) {
                return Boolean.FALSE;
            }
            unfreeze(w, MerchantFundLedger.PAYOUT_FAIL,
                    "支付宝转账失败，冻结额退回余额：" + reason);
            return Boolean.TRUE;
        });
        if (Boolean.TRUE.equals(changed)) {
            log.error("提现转账失败已回滚 withdrawalNo={} reason={}", w.getWithdrawalNo(), reason);
            alertAdmins("WITHDRAW_FAIL:" + w.getWithdrawalNo(),
                    "提现转账失败已自动回滚",
                    "提现单 " + w.getWithdrawalNo() + "（商家 " + w.getMerchantId() + "，¥"
                            + nz(w.getAmount()).toPlainString() + "）支付宝转账失败：" + reason
                            + "。已退回可提现余额，请核对后重新发起或改用线下打款。");
        }
    }

    /** 结果未知时的指数退避：重试次数 +1，next_retry_at = now + min(2^n, 上限) 分钟。 */
    private void backoff(MerchantWithdrawal w, String channelStatus, String note) {
        int retry = w.getRetryCount() == null ? 0 : w.getRetryCount();
        long minutes = Math.min(1L << Math.min(retry, 6), Math.max(1, retryMaxMinutes));
        withdrawalMapper.update(null, new LambdaUpdateWrapper<MerchantWithdrawal>()
                .eq(MerchantWithdrawal::getId, w.getId())
                .eq(MerchantWithdrawal::getStatus, "PROCESSING")
                .set(MerchantWithdrawal::getChannelStatus,
                        channelStatus == null ? "UNKNOWN" : truncate(channelStatus, 32))
                .setSql("retry_count = retry_count + 1")
                .set(MerchantWithdrawal::getNextRetryAt, LocalDateTime.now().plusMinutes(minutes))
                .set(note != null && !note.isBlank(), MerchantWithdrawal::getFailReason, truncate(note, 255))
                .setSql("version = version + 1"));
    }

    @Override
    public MerchantWithdrawal queryWithdrawalTransfer(Long withdrawalId) {
        MerchantWithdrawal w = withdrawalMapper.selectById(withdrawalId);
        if (w == null) {
            throw new BizException("提现申请不存在");
        }
        if (!"ALIPAY_TRANSFER".equals(w.getChannel()) && !"PROCESSING".equals(w.getStatus())) {
            throw new BizException("该提现单为线下打款，无需查询转账结果");
        }
        if ("PROCESSING".equals(w.getStatus())) {
            processOne(w);
        } else {
            // 已终态：只做一致性核对，发现渠道与本地不一致时告警，不自动改状态
            try {
                AlipayGatewayService.TransferQueryResult q = query(w, w.getChannelOrderId());
                if (q.ok()) {
                    boolean mismatch = ("PAID".equals(w.getStatus()) && q.failed())
                            || ("FAILED".equals(w.getStatus()) && q.succeeded());
                    if (mismatch) {
                        alertAdmins("WITHDRAW_RECON:" + w.getWithdrawalNo() + ":" + LocalDate.now(),
                                "提现单状态与渠道不一致",
                                "提现单 " + w.getWithdrawalNo() + " 本地状态 " + w.getStatus()
                                        + "，渠道状态 " + q.status() + "，请人工核对。");
                    }
                }
            } catch (Exception e) {
                log.warn("提现终态核对失败 withdrawalNo={}: {}", w.getWithdrawalNo(), e.getMessage());
            }
        }
        return withdrawalMapper.selectById(withdrawalId);
    }

    @Override
    public int confirmProcessingWithdrawals(int limit) {
        int batch = Math.max(1, Math.min(limit, 200));
        List<MerchantWithdrawal> list = withdrawalMapper.selectList(
                new LambdaQueryWrapper<MerchantWithdrawal>()
                        .eq(MerchantWithdrawal::getStatus, "PROCESSING")
                        .eq(MerchantWithdrawal::getChannel, "ALIPAY_TRANSFER")
                        .and(q -> q.isNull(MerchantWithdrawal::getNextRetryAt)
                                .or().le(MerchantWithdrawal::getNextRetryAt, LocalDateTime.now()))
                        .orderByAsc(MerchantWithdrawal::getId)
                        .last("limit " + batch));
        int processed = 0;
        for (MerchantWithdrawal w : list) {
            try {
                processOne(w);
                processed++;
            } catch (Exception e) {
                log.warn("提现转账确认失败 withdrawalNo={}: {}", w.getWithdrawalNo(), e.getMessage());
                backoff(w, "UNKNOWN", e.getMessage());
            }
        }
        return processed;
    }

    /** 单笔受理中的确认：未拿到渠道单号先幂等重发转账，再查单落库。 */
    private void processOne(MerchantWithdrawal w) {
        String orderId = w.getChannelOrderId();
        if (orderId == null || orderId.isBlank()) {
            AlipayGatewayService.TransferResult tr = transfer(w);
            if (!tr.success()) {
                if (isAmbiguous(tr.subCode())) {
                    // 结果未知：查单（可能渠道已受理），查不到终态就退避
                    applyQueryResult(w, query(w, null), null, null);
                    return;
                }
                failWithdrawal(w, tr.subCode(), tr.subMsg(), null);
                return;
            }
            orderId = tr.orderId();
            withdrawalMapper.update(null, new LambdaUpdateWrapper<MerchantWithdrawal>()
                    .eq(MerchantWithdrawal::getId, w.getId())
                    .eq(MerchantWithdrawal::getStatus, "PROCESSING")
                    .set(MerchantWithdrawal::getChannelOrderId, orderId)
                    .set(MerchantWithdrawal::getChannelStatus, tr.status() == null ? "UNKNOWN" : tr.status()));
        }
        applyQueryResult(w, query(w, orderId), orderId, null);
    }

    @Override
    public int reconcileWithdrawals(int days) {
        LocalDateTime since = LocalDateTime.now().minusDays(Math.max(1, days));
        List<MerchantWithdrawal> list = withdrawalMapper.selectList(
                new LambdaQueryWrapper<MerchantWithdrawal>()
                        .eq(MerchantWithdrawal::getChannel, "ALIPAY_TRANSFER")
                        .in(MerchantWithdrawal::getStatus, Arrays.asList("PROCESSING", "PAID", "FAILED"))
                        .ge(MerchantWithdrawal::getApplyTime, since)
                        .orderByAsc(MerchantWithdrawal::getId)
                        .last("limit 500"));
        int diff = 0;
        for (MerchantWithdrawal w : list) {
            try {
                AlipayGatewayService.TransferQueryResult q = query(w, w.getChannelOrderId());
                if (!q.ok()) {
                    if ("PROCESSING".equals(w.getStatus()) && isOlderThan24h(w)) {
                        diff++;
                        alertAdmins("WITHDRAW_STUCK:" + w.getWithdrawalNo() + ":" + LocalDate.now(),
                                "提现单长期受理中",
                                "提现单 " + w.getWithdrawalNo() + " 已受理超过 24 小时仍未确认，"
                                        + "最近查询失败：" + q.subMsg() + "，请人工核对支付宝转账记录。");
                    }
                    continue;
                }
                if ("PAID".equals(w.getStatus()) && q.failed()) {
                    diff++;
                    alertAdmins("WITHDRAW_RECON:" + w.getWithdrawalNo() + ":" + LocalDate.now(),
                            "提现已打款但渠道显示失败",
                            "提现单 " + w.getWithdrawalNo() + " 本地 PAID，渠道状态 FAIL（"
                                    + (q.failReason() == null ? q.subMsg() : q.failReason())
                                    + "），请人工核对是否重复打款。");
                } else if ("FAILED".equals(w.getStatus()) && q.succeeded()) {
                    diff++;
                    alertAdmins("WITHDRAW_RECON:" + w.getWithdrawalNo() + ":" + LocalDate.now(),
                            "提现已回滚但渠道显示成功",
                            "提现单 " + w.getWithdrawalNo() + " 本地 FAILED（已退回余额），渠道却为 SUCCESS，"
                                    + "存在资金风险，请立即人工核对。");
                } else if ("PROCESSING".equals(w.getStatus())) {
                    applyQueryResult(w, q, w.getChannelOrderId(), null);
                    diff++;
                }
            } catch (Exception e) {
                log.warn("提现对账异常 withdrawalNo={}: {}", w.getWithdrawalNo(), e.getMessage());
            }
        }
        if (diff > 0) {
            log.warn("提现日终对账发现 {} 条需关注记录（窗口 {} 天）", diff, days);
        }
        return diff;
    }

    private boolean isOlderThan24h(MerchantWithdrawal w) {
        LocalDateTime base = w.getAuditTime() != null ? w.getAuditTime() : w.getApplyTime();
        return base != null && base.isBefore(LocalDateTime.now().minusHours(24));
    }

    private AlipayGatewayService.TransferResult transfer(MerchantWithdrawal w) {
        try {
            return alipayGatewayService.transferToAlipay(w.getWithdrawalNo(), w.getAmount(),
                    payeeOf(w), "商家提现打款", "鲜达生鲜商家提现");
        } catch (Exception e) {
            log.warn("支付宝转账调用异常 withdrawalNo={}: {}", w.getWithdrawalNo(), e.getMessage());
            return new AlipayGatewayService.TransferResult(false, null, null, "TRANSFER_ERROR", e.getMessage());
        }
    }

    private String payeeOf(MerchantWithdrawal w) {
        Merchant m = merchantMapper.selectById(w.getMerchantId());
        return m == null ? null : m.getWithdrawAccount();
    }

    private AlipayGatewayService.TransferQueryResult query(MerchantWithdrawal w, String orderId) {
        try {
            return alipayGatewayService.queryTransfer(w.getWithdrawalNo(), orderId);
        } catch (Exception e) {
            log.warn("支付宝转账查询异常 withdrawalNo={}: {}", w.getWithdrawalNo(), e.getMessage());
            return new AlipayGatewayService.TransferQueryResult(false, null, null,
                    null, "QUERY_ERROR", e.getMessage());
        }
    }

    /** 可重试的模糊错误：网络/超时/系统繁忙/响应解析失败，均不可判失败。 */
    private boolean isAmbiguous(String subCode) {
        if (subCode == null || subCode.isBlank()) {
            return true;
        }
        String c = subCode.toUpperCase();
        return c.contains("TRANSFER_ERROR") || c.contains("QUERY_ERROR")
                || c.contains("SYSTEM_ERROR") || c.contains("UNKNOWN_ERROR")
                || c.contains("BAD_RESPONSE") || c.contains("VERIFY_FAIL");
    }

    /** 解冻：冻结额退回可提现余额 + 对应流水（调用方负责事务）。 */
    private void unfreeze(MerchantWithdrawal w, String bizType, String remark) {
        BigDecimal amount = nz(w.getAmount());
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, w.getMerchantId())
                .setSql("frozen_balance = GREATEST(frozen_balance - " + amount.toPlainString() + ", 0)"
                        + ", balance = balance + " + amount.toPlainString()));
        recordLedger(w.getMerchantId(), bizType, w.getWithdrawalNo(), amount, remark);
    }

    private void recordLedger(Long merchantId, String bizType, String bizNo,
                              BigDecimal amount, String remark) {
        try {
            Merchant m = merchantMapper.selectById(merchantId);
            MerchantFundLedger ledger = new MerchantFundLedger();
            ledger.setMerchantId(merchantId);
            ledger.setBizType(bizType);
            ledger.setBizNo(truncate(bizNo, 64));
            ledger.setAmount(nz(amount).setScale(2, RoundingMode.HALF_UP).max(BigDecimal.ZERO));
            ledger.setBalanceAfter(nz(m == null ? null : m.getBalance()));
            ledger.setFrozenAfter(nz(m == null ? null : m.getFrozenBalance()));
            ledger.setRemark(truncate(remark, 255));
            ledger.setCreatedAt(LocalDateTime.now());
            ledgerMapper.insert(ledger);
        } catch (DuplicateKeyException e) {
            // 同一业务事件已记账：唯一键 (biz_type, biz_no) 兜底
        }
    }

    private void alertAdmins(String bizNo, String title, String content) {
        try {
            List<User> admins = userMapper.selectList(new LambdaQueryWrapper<User>()
                    .eq(User::getRole, "ADMIN"));
            if (admins == null || admins.isEmpty()) {
                log.warn("提现告警没有可通知的管理员：{}", title);
                return;
            }
            for (User admin : admins) {
                notificationService.create(admin.getId(), "WITHDRAW", title, content, bizNo, "/admin/finance");
            }
        } catch (Exception e) {
            log.warn("提现告警通知失败：{}", e.getMessage());
        }
    }

    @Override
    public void updateWithdrawAccount(Long merchantId, String account) {
        String trimmed = account == null ? null : account.trim();
        if (trimmed != null && trimmed.length() > 64) {
            throw new BizException("收款账号过长（最多 64 位）");
        }
        Merchant merchant = merchantMapper.selectById(merchantId);
        if (merchant == null) {
            throw new BizException("商家不存在");
        }
        String next = trimmed == null || trimmed.isEmpty() ? null : trimmed;
        if (Objects.equals(merchant.getWithdrawAccount(), next)) {
            return;
        }
        // 首次设置不限制；之后每次变更（含清空）都受冷却期约束，防账号被盗改后立即提现
        boolean firstSetup = merchant.getWithdrawAccount() == null || merchant.getWithdrawAccount().isBlank();
        LocalDateTime changedAt = merchant.getWithdrawAccountChangedAt();
        if (!firstSetup && accountCooldownHours > 0 && changedAt != null
                && LocalDateTime.now().isBefore(changedAt.plusHours(accountCooldownHours))) {
            throw new BizException("收款账号变更冷却中，请在 "
                    + changedAt.plusHours(accountCooldownHours) + " 之后再修改");
        }
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, merchantId)
                .set(Merchant::getWithdrawAccount, next)
                .set(Merchant::getWithdrawAccountChangedAt, LocalDateTime.now()));
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String truncate(String v, int max) {
        if (v == null) {
            return null;
        }
        return v.length() <= max ? v : v.substring(0, max);
    }
}
