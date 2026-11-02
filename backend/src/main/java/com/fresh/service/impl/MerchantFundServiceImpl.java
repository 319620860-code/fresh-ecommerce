package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.MerchantFundVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.MerchantSettlement;
import com.fresh.entity.MerchantWithdrawal;
import com.fresh.entity.Order;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.MerchantSettlementMapper;
import com.fresh.mapper.MerchantWithdrawalMapper;
import com.fresh.service.MerchantFundService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 商家资金服务实现（P3-2 结算 / 提现）。
 */
@Service
public class MerchantFundServiceImpl implements MerchantFundService {

    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private MerchantSettlementMapper settlementMapper;
    @Autowired
    private MerchantWithdrawalMapper withdrawalMapper;
    @Autowired
    private com.fresh.service.AlipayGatewayService alipayGatewayService;

    /** 平台佣金率（默认 5%，可用 SETTLEMENT_COMMISSION_RATE 覆盖） */
    @Value("${settlement.commission-rate:0.05}")
    private BigDecimal commissionRate;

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
        // GREATEST 兜底：极端情况下（已提现）余额不会被冲成负数
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, merchantId)
                .setSql("balance = GREATEST(balance - " + back.toPlainString() + ", 0)"));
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
        if (amount == null || amount.compareTo(new BigDecimal("0.01")) < 0) {
            throw new BizException("提现金额至少 0.01 元");
        }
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
        withdrawalMapper.insert(w);
        return w;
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
    @Transactional
    public void auditWithdrawal(Long withdrawalId, boolean approve, String remark) {
        auditWithdrawal(withdrawalId, approve, remark, null, null);
    }

    @Override
    @Transactional
    public void auditWithdrawal(Long withdrawalId, boolean approve, String remark,
                                String bankSerialNo, String receiptUrl) {
        MerchantWithdrawal w = withdrawalMapper.selectById(withdrawalId);
        if (w == null) {
            throw new BizException("提现申请不存在");
        }
        if (!"APPLIED".equals(w.getStatus())) {
            throw new BizException("该提现申请已处理，请勿重复操作");
        }
        String status = approve ? "PAID" : "REJECTED";
        LocalDateTime now = LocalDateTime.now();

        // ---- 打款模式自动选择 ----
        Merchant merchant = merchantMapper.selectById(w.getMerchantId());
        String payeeAccount = merchant == null ? null : merchant.getWithdrawAccount();
        boolean onlineTransfer = false;
        String serial = bankSerialNo == null || bankSerialNo.isBlank() ? null : bankSerialNo.trim();
        if (approve) {
            // 资金类转账接口强制公钥证书模式：未配置证书（certMode=false）时调网关必报
            // isv.missing-app-cert-sn，因此只有证书就绪才走线上转账，否则线下打款分支
            if (alipayGatewayService.enabled() && alipayGatewayService.certMode()
                    && payeeAccount != null && !payeeAccount.isBlank()) {
                // 线上转账：实时转账到商家支付宝账户，凭证登记支付宝转账单号（out_biz_no=提现单号保证幂等）
                com.fresh.service.AlipayGatewayService.TransferResult tr =
                        alipayGatewayService.transferToAlipay(w.getWithdrawalNo(), w.getAmount(), payeeAccount,
                                "商家提现打款", remark == null || remark.isBlank() ? "鲜达生鲜商家提现" : remark.trim());
                if (!tr.success()) {
                    // 权限/账户错误：不扣款、保持 APPLIED，把网关原因透出给管理端
                    String reason = tr.subCode() == null ? "unknown" : tr.subCode();
                    throw new BizException("支付宝转账失败：" + reason + " - "
                            + (tr.subMsg() == null ? "未知错误" : tr.subMsg()));
                }
                onlineTransfer = true;
                serial = tr.orderId();
                remark = "支付宝转账" + ("DEALING".equals(tr.status()) ? "受理中（资金已出平台）" : "已到账")
                        + " → " + payeeAccount;
            } else if (serial == null || serial.length() < 6) {
                // 线下打款模式：必须有可核对的流水号
                throw new BizException("商家未设置收款支付宝账户，请线下打款并登记银行流水号（至少 6 位）");
            }
        }

        int rows = withdrawalMapper.update(null, new LambdaUpdateWrapper<MerchantWithdrawal>()
                .eq(MerchantWithdrawal::getId, withdrawalId)
                .eq(MerchantWithdrawal::getStatus, "APPLIED")
                .set(MerchantWithdrawal::getStatus, status)
                .set(MerchantWithdrawal::getAuditRemark,
                        remark == null || remark.isBlank() ? (approve ? "审核通过，已打款" : "审核驳回") : remark.trim())
                .set(MerchantWithdrawal::getAuditTime, now)
                // 打款凭证：线上转账登记支付宝转账单号，线下打款登记银行流水号；商家侧可核对
                .set(approve && serial != null && !serial.isBlank(), MerchantWithdrawal::getBankSerialNo, serial)
                .set(approve && !onlineTransfer && receiptUrl != null && !receiptUrl.isBlank(),
                        MerchantWithdrawal::getReceiptUrl, receiptUrl == null ? null : receiptUrl.trim())
                .set(approve, MerchantWithdrawal::getPaidAt, now));
        if (rows == 0) {
            throw new BizException("提现状态已变更，请刷新后重试");
        }
        String amount = nz(w.getAmount()).toPlainString();
        if (approve) {
            // 打款：冻结额扣除（线上转账资金已实时出平台；线下打款视为同刻出平台）
            merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                    .eq(Merchant::getId, w.getMerchantId())
                    .setSql("frozen_balance = GREATEST(frozen_balance - " + amount + ", 0)"));
        } else {
            // 驳回：解冻并退回可提现余额
            merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                    .eq(Merchant::getId, w.getMerchantId())
                    .setSql("frozen_balance = GREATEST(frozen_balance - " + amount + ", 0)"
                            + ", balance = balance + " + amount));
        }
    }

    @Override
    public void updateWithdrawAccount(Long merchantId, String account) {
        String trimmed = account == null ? null : account.trim();
        if (trimmed != null && trimmed.length() > 64) {
            throw new BizException("收款账号过长（最多 64 位）");
        }
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, merchantId)
                .set(Merchant::getWithdrawAccount, trimmed == null || trimmed.isEmpty() ? null : trimmed));
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
