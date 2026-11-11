package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.AfterSaleApplyForm;
import com.fresh.dto.AfterSaleTicketVO;
import com.fresh.dto.RefundLine;
import com.fresh.entity.AfterSaleTicket;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.OrderRefund;
import com.fresh.entity.OrderRefundItem;
import com.fresh.entity.Product;
import com.fresh.mapper.AfterSaleTicketMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.OrderRefundItemMapper;
import com.fresh.mapper.OrderRefundMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.AfterSaleService;
import com.fresh.service.NotificationService;
import com.fresh.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 售后工单服务实现（D1）。
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li><b>复用而非新建退款链路</b>：自动通道直接调用既有的
 *       {@link OrderService#applyRefund} + {@link OrderService#auditRefund}，
 *       与人工审核走完全相同的原子退款（CAS 幂等、分摊无分位误差、R-01 已修复的回补逻辑）；</li>
 *   <li><b>失败可退化</b>：自动通道任何一步失败，工单回落 PENDING 转人工，
 *       用户举证不丢失，绝不出现「提交成功但哪里都找不到」；</li>
 *   <li><b>风控前置</b>：单笔金额上限 + 7 日频次/累计金额上限，超限转人工，
 *       防「极速赔」被批量薅。</li>
 * </ul>
 */
@Service
public class AfterSaleServiceImpl implements AfterSaleService {

    private static final Logger log = LoggerFactory.getLogger(AfterSaleServiceImpl.class);

    /** 合法的问题类型 */
    private static final Set<String> TYPES = Set.of("QUALITY", "WEIGHT", "DAMAGE", "WRONG", "OTHER");
    private static final java.util.Map<String, String> TYPE_TEXT = new java.util.LinkedHashMap<>() {{
        put("QUALITY", "商品变质");
        put("WEIGHT", "缺重少称");
        put("DAMAGE", "包装破损");
        put("WRONG", "发错商品");
        put("OTHER", "其他问题");
    }};
    private static final java.util.Map<String, String> STATUS_TEXT = new java.util.LinkedHashMap<>() {{
        put("PENDING", "待处理");
        put("REFUNDING", "退款处理中");
        put("REFUNDED", "已退款");
        put("REJECTED", "商家已拒绝");
        put("CLOSED", "已关闭");
    }};
    /**
     * 凭证地址白名单：只接受凭证上传接口签发的 /evidence/<安全文件名>。
     * 不校验则客户端可写入任意 URL（外链追踪、javascript: 协议、data: 内联脚本），
     * 工单在商家/平台端渲染图片时即成为注入入口。
     */
    private static final java.util.regex.Pattern EVIDENCE_URL_PATTERN =
            java.util.regex.Pattern.compile(
                    "^/evidence/[A-Za-z0-9._-]+\\.(jpg|jpeg|png|webp|pdf)$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    @Autowired
    private AfterSaleTicketMapper ticketMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private OrderService orderService;
    /** 极速赔静默退款：退款内核不再单独发「退款已完成」，由工单侧统一发一条 AS 通知，避免同一事件两条消息 */
    @Autowired
    private RefundService refundService;
    @Autowired
    private NotificationService notificationService;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private OrderRefundMapper orderRefundMapper;
    @Autowired
    private OrderRefundItemMapper orderRefundItemMapper;

    /** 售后窗口（天）：已完成订单自收货起可申请，与 refund.after-sale-days 保持一致 */
    @Value("${refund.after-sale-days:7}")
    private int afterSaleDays;

    /** 极速赔单笔金额上限（元），默认 50 */
    @Value("${aftersale.fast.max-amount:50}")
    private BigDecimal fastMaxAmount;

    /** 极速赔 7 日自动通过次数上限，默认 3 */
    @Value("${aftersale.fast.max-count-7d:3}")
    private int fastMaxCount7d;

    /** 极速赔 7 日自动通过累计金额上限（元），默认 200 */
    @Value("${aftersale.fast.max-total-7d:200}")
    private BigDecimal fastMaxTotal7d;

    /** 工单处理时限（小时），默认 24，仅用于展示与催办对齐 */
    @Value("${aftersale.sla-hours:24}")
    private int slaHours;

    @Override
    public AfterSaleTicketVO apply(Long userId, AfterSaleApplyForm form) {
        if (form == null || form.getOrderNo() == null || form.getOrderNo().isBlank()) {
            throw new BizException("订单编号不能为空");
        }
        String type = form.getType() == null ? "" : form.getType().trim();
        if (!TYPES.contains(type)) {
            throw new BizException("请选择问题类型");
        }
        String reason = form.getReason() == null ? "" : form.getReason().trim();
        if (reason.length() < 10 || reason.length() > 500) {
            throw new BizException("问题描述需 10~500 字，请补充现场细节（如商品状态、打开时间）");
        }
        int quantity = form.getQuantity() == null || form.getQuantity() < 1 ? 1 : form.getQuantity();

        // 1. 订单准入（本人 + 状态 + 售后窗口），与 applyRefund 口径一致
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, form.getOrderNo()).last("limit 1"));
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("订单不存在");
        }
        if ("COMPLETED".equals(order.getStatus())) {
            if (afterSaleDays <= 0) {
                throw new BizException("订单已完成，无法申请售后");
            }
            LocalDateTime received = order.getReceiveTime();
            if (received == null || received.isBefore(LocalDateTime.now().minusDays(afterSaleDays))) {
                throw new BizException("订单已完成超过 " + afterSaleDays + " 天，超出售后窗口");
            }
        } else if ("PAID".equals(order.getStatus())) {
            // 售后针对「已收到的商品」：未发货不存在商品争议，退款诉求走整单退款/取消通道
            throw new BizException("订单尚未发货：退款请使用「取消并退款」，售后申请请在收货后提交");
        } else if (!Set.of("SHIPPED", "DELIVERED").contains(order.getStatus())) {
            throw new BizException("当前订单状态不可申请售后");
        }
        String rs = order.getRefundStatus() == null ? "NONE" : order.getRefundStatus();
        if ("APPLIED".equals(rs) || "APPROVED".equals(rs)) {
            throw new BizException("该订单有退款正在审核中，请勿重复申请");
        }

        // 2. 明细归属与件数校验
        OrderItem item = null;
        if (form.getOrderItemId() != null) {
            item = orderItemMapper.selectById(form.getOrderItemId());
            if (item == null || !item.getOrderId().equals(order.getId())) {
                throw new BizException("售后商品不属于该订单");
            }
            int totalQty = item.getQuantity() == null ? 0 : item.getQuantity();
            if (quantity > totalQty) {
                throw new BizException("「" + item.getProductName() + "」最多可退 "
                        + item.getQuantity() + " 件");
            }
            // 可退件数必须扣掉「已退款件数」与「在审/已赔工单件数」，
            // 否则同一件商品可以退完再申请售后，件数被重复索赔（金额虽封顶，但会挤占其它行的额度）。
            // 缺重补差只退差额、不退货，不占用商品件数。
            if (!"WEIGHT".equals(type)) {
                int refundedQty = refundedQuantity(order.getId(), item.getId());
                int occupiedQty = occupiedAfterSaleQuantity(order.getId(), item.getId());
                int remainQty = Math.max(0, totalQty - refundedQty - occupiedQty);
                if (quantity > remainQty) {
                    throw new BizException("「" + item.getProductName() + "」可退 " + remainQty
                            + " 件（已退 " + refundedQty + " 件"
                            + (occupiedQty > 0 ? "，售后处理中 " + occupiedQty + " 件" : "")
                            + "），请调整申请件数");
                }
            }
        }

        // 3. 预估退款金额
        //    WEIGHT（缺重少称）：必须指定明细，且商品须配置标重；按「实重低于标重×(1-容忍) 的部分」
        //    占标重比例 × 单价 × 件数 计算补差金额，仅在超出允许偏差时才赔付（D2）。
        //    其余类型：复用 applyRefund 同口径的实付比例分摊。
        BigDecimal estimate;
        Integer usedSpecWeight = null;
        Integer usedActualWeight = null;
        BigDecimal refundDiff = null;
        boolean noShortage = false;
        /** 缺重交叉核验不通过的原因（非空即强制转人工） */
        String weightRiskRemark = null;
        if ("WEIGHT".equals(type)) {
            if (item == null) {
                throw new BizException("缺重少称需选择具体商品");
            }
            // 缺重核验基于收货后的实测实重：未发货/未签收的订单不存在真实实重，
            // 允许申报会形成「未收货先索赔」的套利漏洞，因此硬性要求已发货状态
            if (!Set.of("SHIPPED", "DELIVERED", "COMPLETED").contains(order.getStatus())) {
                throw new BizException("订单尚未发货，缺重核验请在收货后申请");
            }
            Product prod = productMapper.selectById(item.getProductId());
            if (prod == null || prod.getSpecWeight() == null || prod.getSpecWeight() <= 0) {
                // 商品未配置标重：无法自动核算，转人工核实
                estimate = BigDecimal.ZERO;
                usedSpecWeight = prod == null ? null : prod.getSpecWeight();
            } else {
                Integer reported = form.getActualWeight();
                Integer source = item.getActualWeight();
                // 交叉核验：商家拣货时已称重则以其记录为准（用户自报数据不可单独作为赔付依据）；
                // 双方偏差超过 5% 说明存在争议，转人工判断，二者取信不会自动赔付
                boolean weightDisputed = false;
                Integer actual;
                if (source != null && source > 0) {
                    actual = source;
                    if (reported != null && reported > 0 && reported != source) {
                        BigDecimal dev = BigDecimal.valueOf(Math.abs((long) reported - source))
                                .divide(BigDecimal.valueOf(source), 4, RoundingMode.HALF_UP);
                        if (dev.compareTo(new BigDecimal("0.05")) > 0) {
                            weightDisputed = true;
                        }
                    }
                } else {
                    // 商家未称重：采信用户填报，但后续「无凭证转人工」规则生效，
                    // 用户须上传电子秤读数照片才能走自动通道
                    actual = reported;
                }
                if (actual == null || actual <= 0) {
                    throw new BizException("请填写实测实重（克）后再提交缺重工单");
                }
                BigDecimal tol = prod.getWeightTolerance() == null ? BigDecimal.ZERO : prod.getWeightTolerance();
                // 实重是「整行」读数（用户实测与商家拣货称重都记在 order_item.actual_weight 一个数上），
                // 所以阈值与缺重比例的分母都必须是 标重×件数；按单件标重算，两件装几乎永远不会被判缺重。
                long specTotal = (long) prod.getSpecWeight() * quantity;
                int threshold = (int) Math.floor(
                        specTotal * BigDecimal.ONE.subtract(tol).doubleValue());
                usedSpecWeight = prod.getSpecWeight();
                usedActualWeight = actual;
                if (weightDisputed) {
                    // 争议件仍按商家称重预估（用户可能少报），但一定转人工复核
                    weightRiskRemark = String.format(
                            "用户填报实重 %dg 与商家称重 %dg 偏差超过 5%%，转人工核实", reported, source);
                }
                if (actual >= threshold) {
                    // 实重在允许偏差内（或高于标重）：无需补差，单据直接关闭并公示。
                    // 争议件例外：用户主张缺重、商家称重达标，双方数据冲突必须交商家复核
                    if (!weightDisputed) {
                        noShortage = true;
                    }
                    estimate = BigDecimal.ZERO;
                } else {
                    // 仅补偿超出容忍的部分重量
                    BigDecimal shortage = BigDecimal.valueOf(threshold - actual);
                    BigDecimal rate = shortage.divide(
                            BigDecimal.valueOf(specTotal), 4, RoundingMode.HALF_UP);
                    refundDiff = nz(item.getPrice())
                            .multiply(rate)
                            .multiply(BigDecimal.valueOf(quantity))
                            .setScale(2, RoundingMode.HALF_UP)
                            .max(BigDecimal.ZERO);
                    estimate = refundDiff;
                }
            }
        } else {
            estimate = estimateRefund(order, item, quantity);
        }

        // 3.5 累计赔付封顶（明细 + 订单两层）：
        //     在审（PENDING/REFUNDING）与已赔工单都占用额度，否则同一明细可叠多张待审工单
        //     各自按满额获批（T5.5）；订单层再以「实付 - 已退/已补偿 - 在审工单」为硬天花板，
        //     与 compensate 的行锁封顶互为兜底（与 7 日次数/金额风控互补）。
        if (estimate.signum() > 0) {
            List<AfterSaleTicket> occupied = ticketMapper.selectList(new LambdaQueryWrapper<AfterSaleTicket>()
                    .eq(AfterSaleTicket::getOrderId, order.getId())
                    .in(AfterSaleTicket::getStatus, "PENDING", "REFUNDING", "REFUNDED"));
            final Long cappedItemId = item == null ? null : item.getId();
            if (cappedItemId != null) {
                BigDecimal already = occupied.stream()
                        .filter(t -> Objects.equals(t.getOrderItemId(), cappedItemId))
                        .map(AfterSaleServiceImpl::ticketOccupiedAmount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                BigDecimal itemPaid = nz(item.getPrice())
                        .multiply(BigDecimal.valueOf(item.getQuantity() == null ? 1 : item.getQuantity()));
                BigDecimal remaining = itemPaid.subtract(already).max(BigDecimal.ZERO);
                if (estimate.compareTo(remaining) > 0) {
                    estimate = remaining;
                    if (refundDiff != null) {
                        refundDiff = remaining;
                    }
                }
            }
            if (estimate.signum() > 0) {
                // 已完成赔付已体现在 payment.refund_amount 中（compensableRemaining 已扣除），
                // 这里只额外占用「在审」工单的额度，避免重复扣减
                BigDecimal occupiedOrder = occupied.stream()
                        .filter(t -> "PENDING".equals(t.getStatus()) || "REFUNDING".equals(t.getStatus()))
                        .map(AfterSaleServiceImpl::ticketOccupiedAmount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                BigDecimal orderRemaining = orderService.compensableRemaining(order.getId())
                        .subtract(occupiedOrder).max(BigDecimal.ZERO);
                if (orderRemaining.signum() <= 0) {
                    throw new BizException("该订单累计退款/补偿（含在审工单）已达实付金额，无法继续申请售后");
                }
                if (estimate.compareTo(orderRemaining) > 0) {
                    estimate = orderRemaining;
                    if (refundDiff != null) {
                        refundDiff = orderRemaining;
                    }
                }
            }
        }

        // 4. 凭证规整：白名单校验 + 去重 + 限长（仅接受上传接口签发的路径）
        List<String> evidence = new ArrayList<>();
        if (form.getEvidenceUrls() != null) {
            for (String u : form.getEvidenceUrls()) {
                if (u == null || u.isBlank()) {
                    continue;
                }
                String url = u.trim();
                if (!EVIDENCE_URL_PATTERN.matcher(url).matches()) {
                    throw new BizException("凭证图片地址非法，请通过售后凭证上传接口获取");
                }
                if (evidence.size() < 6 && !evidence.contains(url)) {
                    evidence.add(url);
                }
            }
        }

        // 5. 风控判定：单笔金额 + 7 日频次 + 7 日累计金额，任一超限 → 转人工
        boolean risk = false;
        String riskRemark = null;
        if (estimate.compareTo(fastMaxAmount) > 0) {
            risk = true;
            riskRemark = "预估金额超过极速赔上限 ¥" + fastMaxAmount.toPlainString();
        } else {
            LocalDateTime since = LocalDateTime.now().minusDays(7);
            List<AfterSaleTicket> recent = ticketMapper.selectList(new LambdaQueryWrapper<AfterSaleTicket>()
                    .eq(AfterSaleTicket::getUserId, userId)
                    // 口径：7 日内所有已通过（已退款）的工单都计入频次/金额，不再限定 auto_approved=1。
                    // 否则被风控转人工的工单不计入，用户可以反复触发人工审核绕开频次上限。
                    .eq(AfterSaleTicket::getStatus, "REFUNDED")
                    .gt(AfterSaleTicket::getCreatedAt, since));
            // 同收货手机号聚合：同一收货人换账号重复索赔时同样占用额度（仅按 userId 聚合可被刷号绕过）
            String receiverPhone = order.getReceiverPhone();
            if (receiverPhone != null && !receiverPhone.isBlank()) {
                List<Order> sameReceiverOrders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                        .eq(Order::getReceiverPhone, receiverPhone)
                        .ne(Order::getUserId, userId));
                if (sameReceiverOrders != null && !sameReceiverOrders.isEmpty()) {
                    List<Long> siblingIds = sameReceiverOrders.stream().map(Order::getId).toList();
                    List<AfterSaleTicket> sibling = ticketMapper.selectList(
                            new LambdaQueryWrapper<AfterSaleTicket>()
                                    .in(AfterSaleTicket::getOrderId, siblingIds)
                                    .eq(AfterSaleTicket::getStatus, "REFUNDED")
                                    .gt(AfterSaleTicket::getCreatedAt, since));
                    if (sibling != null && !sibling.isEmpty()) {
                        recent = new ArrayList<>(recent);
                        recent.addAll(sibling);
                    }
                }
            }
            if (recent.size() >= fastMaxCount7d) {
                risk = true;
                riskRemark = "7 日内极速赔次数已达上限";
            } else {
                BigDecimal total = BigDecimal.ZERO;
                for (AfterSaleTicket t : recent) {
                    total = total.add(t.getApplyAmount() == null ? BigDecimal.ZERO : t.getApplyAmount());
                }
                if (total.add(estimate).compareTo(fastMaxTotal7d) > 0) {
                    risk = true;
                    riskRemark = "7 日内极速赔累计金额已达上限";
                }
            }
        }
        // 缺重交叉核验不通过：金额估算不可单独采信，强制人工复核
        if (!risk && weightRiskRemark != null) {
            risk = true;
            riskRemark = weightRiskRemark;
        }
        // 无凭证不走自动通道（举证是极速赔的前提）
        if (!risk && evidence.isEmpty()) {
            risk = true;
            riskRemark = "未上传凭证，转人工核实";
        }

        // 6. 落库工单（先 PENDING，自动通道成功后再更新）
        LocalDateTime now = LocalDateTime.now();
        AfterSaleTicket ticket = new AfterSaleTicket();
        ticket.setTicketNo(genTicketNo());
        ticket.setOrderId(order.getId());
        ticket.setOrderNo(order.getOrderNo());
        ticket.setOrderItemId(item == null ? null : item.getId());
        ticket.setProductId(item == null ? null : item.getProductId());
        ticket.setProductName(item == null ? "整单商品" : item.getProductName());
        ticket.setUserId(userId);
        ticket.setMerchantId(order.getMerchantId());
        ticket.setType(type);
        ticket.setReason(reason);
        ticket.setEvidenceUrls(evidence.isEmpty() ? null : String.join(",", evidence));
        ticket.setQuantity(quantity);
        ticket.setApplyAmount(estimate);
        ticket.setSpecWeight(usedSpecWeight);
        ticket.setActualWeight(usedActualWeight);
        ticket.setRefundDiff(refundDiff);
        ticket.setStatus("PENDING");
        ticket.setAutoApproved(0);
        ticket.setRiskFlag(risk ? 1 : 0);
        ticket.setSlaDeadline(now.plusHours(slaHours));
        ticket.setHandleRemark(risk ? riskRemark : null);
        ticket.setCreatedAt(now);
        ticketMapper.insert(ticket);

        // 7. 缺重但仍在允许偏差内（或高于标重）：无需补差，直接关闭并公示，不进入退款
        if (noShortage) {
            ticketMapper.update(null, new LambdaUpdateWrapper<AfterSaleTicket>()
                    .eq(AfterSaleTicket::getId, ticket.getId())
                    .eq(AfterSaleTicket::getStatus, "PENDING")
                    .set(AfterSaleTicket::getStatus, "CLOSED")
                    .set(AfterSaleTicket::getHandleRemark,
                            "实测实重不低于标重（或仍在允许偏差范围内），无需补差")
                    .set(AfterSaleTicket::getHandledAt, LocalDateTime.now()));
            return toVO(ticketMapper.selectById(ticket.getId()));
        }

        // 8. 极速赔自动通道（低风险）；失败自动回落人工
        //    WEIGHT 走 compensate 精准补差（只退缺重部分，不动订单状态/库存）；
        //    其余类型走 applyRefund+auditRefund 整件退款（与人工审核完全同一原子路径）。
        if (!risk) {
            /** 本次自动退款使用的退款单号，用于异常后判断退款是否真的出金 */
            String autoRefundNo = null;
            /** 实际到账金额：部分退款可能被剩余额度削峰，不能直接用工单预估值 */
            BigDecimal actualAmount = estimate;
            try {
                String refundNo;
                String okRemark;
                String notifyTitle;
                String notifyBody;
                if ("WEIGHT".equals(type)) {
                    refundNo = orderService.compensate(userId, order.getOrderNo(),
                            "【缺重补差·极速赔】" + reason, estimate);
                    okRemark = "缺重自动补差：标重 " + usedSpecWeight + "g / 实重 " + usedActualWeight
                            + "g，已退 ¥" + estimate.toPlainString();
                    notifyTitle = "缺重补差已到账";
                    notifyBody = "工单 " + ticket.getTicketNo() + " 已自动补差 ¥"
                            + estimate.toPlainString() + " 原路退回（标重 " + usedSpecWeight
                            + "g / 实重 " + usedActualWeight + "g），请注意查收。";
                } else {
                    List<RefundLine> lines = new ArrayList<>();
                    RefundLine rl = new RefundLine();
                    rl.setOrderItemId(item.getId());
                    rl.setQuantity(quantity);
                    lines.add(rl);
                    orderService.applyRefund(userId, order.getOrderNo(),
                            "【售后极速赔·" + TYPE_TEXT.get(type) + "】" + reason, lines, ticket.getId());
                    // applyRefund 与 auditRefund 是两个独立事务：先记下本次退款单号，
                    // 万一 audit 抛错，异常分支才能把残留的 APPLIED 申请撤回（否则 48h 后会被再同意一次）
                    Order claimedOrder = orderMapper.selectById(order.getId());
                    autoRefundNo = claimedOrder == null ? null : claimedOrder.getRefundNo();
                    // notifyUser=false：工单侧下面会发「售后已自动退款」，避免同一笔退款收到两条站内信
                    refundService.auditRefund(order.getMerchantId(), order.getOrderNo(), true,
                            "售后极速赔：凭证齐全小额自动审核通过", false);
                    // auditRefund 在独立事务里更新订单，入参 order 是执行前的快照，
                    // 必须回查才能拿到本次退款单号（否则工单 refund_no 为空，售后通知/详情缺单号）
                    Order refundedOrder = orderMapper.selectById(order.getId());
                    refundNo = refundedOrder == null ? null : refundedOrder.getRefundNo();
                    if (refundedOrder != null && nz(refundedOrder.getRefundAmount()).signum() > 0) {
                        actualAmount = refundedOrder.getRefundAmount();
                    }
                    okRemark = "凭证齐全，系统自动审核通过并原路退款";
                    notifyTitle = "售后已自动退款";
                    notifyBody = "工单 " + ticket.getTicketNo() + " 已通过极速赔自动审核，退款 ¥"
                            + actualAmount.toPlainString() + " 原路退回，请注意查收。";
                }
                ticketMapper.update(null, new LambdaUpdateWrapper<AfterSaleTicket>()
                        .eq(AfterSaleTicket::getId, ticket.getId())
                        .eq(AfterSaleTicket::getStatus, "PENDING")
                        .set(AfterSaleTicket::getStatus, "REFUNDED")
                        .set(AfterSaleTicket::getAutoApproved, 1)
                        .set(AfterSaleTicket::getRefundNo, refundNo)
                        .set(AfterSaleTicket::getRefundDiff, actualAmount)
                        .set(AfterSaleTicket::getHandledAt, LocalDateTime.now())
                        .set(AfterSaleTicket::getHandleRemark, okRemark));
                notificationService.create(userId, "AFTER_SALE", notifyTitle, notifyBody,
                        "AFTER_SALE_AUTO:" + ticket.getTicketNo(), "/order/" + order.getOrderNo());
            } catch (Exception e) {
                // 自动通道失败不丢单：保持 PENDING 转人工，记录回退原因
                log.warn("售后极速赔自动通道失败，转人工: ticketNo={}, err={}",
                        ticket.getTicketNo(), e.getMessage());
                // 钱可能已经出去了（audit 已提交但后续更新失败），也可能卡在 APPLIED 等 48h 自动同意：
                // 两种都要在这里收口，否则同一张凭证会被赔两次、或订单被系统二次退款
                if (settleAutoChannelFailure(order, ticket, autoRefundNo)) {
                    return toVO(ticketMapper.selectById(ticket.getId()));
                }
                ticketMapper.update(null, new LambdaUpdateWrapper<AfterSaleTicket>()
                        .eq(AfterSaleTicket::getId, ticket.getId())
                        .eq(AfterSaleTicket::getStatus, "PENDING")
                        .set(AfterSaleTicket::getHandleRemark,
                                "自动审核未通过（" + e.getMessage() + "），已转人工处理"));
                notifyMerchant(order, ticket, TYPE_TEXT.get(type));
            }
        } else {
            notifyMerchant(order, ticket, TYPE_TEXT.get(type));
        }

        AfterSaleTicket saved = ticketMapper.selectById(ticket.getId());
        return toVO(saved);
    }

    /**
     * 极速赔自动通道异常后的收口。
     *
     * <p>applyRefund 与 auditRefund 分属两个事务：audit 抛错时退款单会残留在 APPLIED，
     * 48 小时后「商家审核超时自动同意」会拿同一张凭证再赔一次；而如果 audit 已提交、
     * 只是后面的工单更新失败，钱其实已经出去了。两种状态必须分别处理：</p>
     * <ul>
     *   <li>退款单仍 APPLIED：静默驳回，释放订单的退款通道，工单转人工；</li>
     *   <li>退款已出金（REFUNDED/PARTIAL_REFUNDED）：工单按已退款收口，杜绝二次赔付；</li>
     *   <li>其余：不做处理，保持 PENDING 转人工。</li>
     * </ul>
     *
     * @return true 表示已按「退款成功」收口，调用方应直接返回
     */
    private boolean settleAutoChannelFailure(Order order, AfterSaleTicket ticket, String refundNo) {
        if (refundNo == null) {
            return false;
        }
        Order latest = orderMapper.selectById(order.getId());
        if (latest == null || !refundNo.equals(latest.getRefundNo())) {
            return false;
        }
        String rs = latest.getRefundStatus() == null ? "NONE" : latest.getRefundStatus();
        if ("APPLIED".equals(rs)) {
            try {
                refundService.auditRefund(latest.getMerchantId(), latest.getOrderNo(), false,
                        "售后极速赔自动审核异常，退款申请已撤回", false);
            } catch (Exception ex) {
                // 撤回失败就交给超时任务兜底，但至少要留下可追踪的日志
                log.warn("售后极速赔撤回退款申请失败: orderNo={}, err={}",
                        latest.getOrderNo(), ex.getMessage());
            }
            return false;
        }
        if (!Set.of("REFUNDED", "PARTIAL_REFUNDED").contains(rs)) {
            return false;
        }
        BigDecimal amount = nz(latest.getRefundAmount());
        int updated = ticketMapper.update(null, new LambdaUpdateWrapper<AfterSaleTicket>()
                .eq(AfterSaleTicket::getId, ticket.getId())
                .eq(AfterSaleTicket::getStatus, "PENDING")
                .set(AfterSaleTicket::getStatus, "REFUNDED")
                .set(AfterSaleTicket::getAutoApproved, 1)
                .set(AfterSaleTicket::getRefundNo, refundNo)
                .set(AfterSaleTicket::getRefundDiff, amount)
                .set(AfterSaleTicket::getHandledAt, LocalDateTime.now())
                .set(AfterSaleTicket::getHandleRemark, "退款已到账，工单自动收口"));
        if (updated <= 0) {
            return false;
        }
        notificationService.create(ticket.getUserId(), "AFTER_SALE", "售后已自动退款",
                "工单 " + ticket.getTicketNo() + " 退款 ¥" + amount.toPlainString()
                        + " 已原路退回，请注意查收。",
                "AFTER_SALE_AUTO:" + ticket.getTicketNo(), "/order/" + order.getOrderNo());
        return true;
    }

    @Override
    public List<AfterSaleTicketVO> myTickets(Long userId) {
        List<AfterSaleTicket> tickets = ticketMapper.selectList(new LambdaQueryWrapper<AfterSaleTicket>()
                .eq(AfterSaleTicket::getUserId, userId)
                .orderByDesc(AfterSaleTicket::getCreatedAt));
        List<AfterSaleTicketVO> vos = new ArrayList<>();
        for (AfterSaleTicket t : tickets) {
            vos.add(toVO(t));
        }
        return vos;
    }

    @Override
    @Transactional
    public AfterSaleTicketVO handleByMerchant(Long merchantId, String ticketNo, String action, String remark) {
        boolean approve;
        if ("APPROVE".equals(action)) {
            approve = true;
        } else if ("REJECT".equals(action)) {
            approve = false;
        } else {
            throw new BizException("无效的处理动作");
        }
        AfterSaleTicket ticket = ticketMapper.selectOne(new LambdaQueryWrapper<AfterSaleTicket>()
                .eq(AfterSaleTicket::getTicketNo, ticketNo).last("limit 1"));
        if (ticket == null) {
            throw new BizException("售后工单不存在");
        }
        if (!Objects.equals(ticket.getMerchantId(), merchantId)) {
            throw new BizException("无权处理该工单");
        }
        if (!"PENDING".equals(ticket.getStatus())) {
            throw new BizException("该工单已处理完成，请勿重复操作");
        }
        Order order = ticket.getOrderId() == null ? null : orderMapper.selectById(ticket.getOrderId());
        if (order == null || !Objects.equals(order.getMerchantId(), merchantId)) {
            throw new BizException("订单不存在或无权处理");
        }

        // CAS 抢占：PENDING → REFUNDING，重复点击/并发只有一次能进入退款
        AfterSaleTicket lock = new AfterSaleTicket();
        lock.setStatus("REFUNDING");
        int locked = ticketMapper.update(lock, new LambdaUpdateWrapper<AfterSaleTicket>()
                .eq(AfterSaleTicket::getId, ticket.getId())
                .eq(AfterSaleTicket::getStatus, "PENDING"));
        if (locked == 0) {
            throw new BizException("该工单已处理完成，请勿重复操作");
        }

        String refundNo = null;
        // 审核时的实际赔付额：申请额可能高于订单剩余可赔额度（申请后订单又退过款），
        // 必须按 compensate 的硬天花板二次封顶，并以实赔额回写工单/通知
        BigDecimal actualAmount = nz(ticket.getApplyAmount());
        try {
            if (approve && actualAmount.signum() > 0) {
                BigDecimal remaining = orderService.compensableRemaining(order.getId());
                if (remaining.signum() <= 0) {
                    throw new BizException("该订单累计退款/补偿已达实付金额，无法继续赔付");
                }
                if (actualAmount.compareTo(remaining) > 0) {
                    actualAmount = remaining;
                }
                // 复用精准赔付：只退回补偿金额，不取消订单、不回补库存（与「商品还在、只赔瑕疵」语义一致）
                refundNo = orderService.compensate(order.getUserId(), order.getOrderNo(),
                        "售后工单 " + ticket.getTicketNo() + " 商家同意退款", actualAmount);
            }
        } catch (RuntimeException e) {
            // 退款失败回到待处理，商家可重试；绝不停留在中间态吞掉工单
            AfterSaleTicket revert = new AfterSaleTicket();
            revert.setId(ticket.getId());
            revert.setStatus("PENDING");
            ticketMapper.updateById(revert);
            throw e;
        }

        String trimmed = remark == null || remark.isBlank() ? null : remark.trim();
        AfterSaleTicket done = new AfterSaleTicket();
        done.setId(ticket.getId());
        done.setStatus(approve ? "REFUNDED" : "REJECTED");
        done.setRefundNo(refundNo);
        done.setRefundDiff(approve ? actualAmount : ticket.getRefundDiff());
        done.setHandledAt(LocalDateTime.now());
        done.setHandleRemark(approve
                ? (trimmed == null ? "商家同意退款，已原路退回" : "商家同意退款：" + trimmed)
                : (trimmed == null ? "商家拒绝了该售后申请" : "商家拒绝：" + trimmed));
        ticketMapper.updateById(done);

        String amountText = actualAmount.toPlainString();
        if (approve) {
            notificationService.create(order.getUserId(), "AFTER_SALE",
                    "商家已同意你的售后申请",
                    "工单 " + ticket.getTicketNo() + " 商家已同意退款 ¥" + amountText + " 原路退回"
                            + (trimmed == null ? "" : "，备注：" + trimmed) + "。",
                    "AFTER_SALE_MERCHANT:" + ticket.getTicketNo(), "/order/" + order.getOrderNo());
        } else {
            notificationService.create(order.getUserId(), "AFTER_SALE",
                    "售后工单处理结果：商家已拒绝",
                    "工单 " + ticket.getTicketNo() + " 商家已拒绝"
                            + (trimmed == null ? "" : "，原因：" + trimmed)
                            + "。如需继续协商可联系平台客服，或直接申请平台介入。",
                    "AFTER_SALE_MERCHANT:" + ticket.getTicketNo(),
                    "/order/" + order.getOrderNo() + "?escalate=1");
        }
        return toVO(ticketMapper.selectById(ticket.getId()));
    }

    @Override
    public List<AfterSaleTicketVO> ticketsOfOrder(Long orderId) {
        if (orderId == null) {
            return List.of();
        }
        return ticketMapper.selectList(new LambdaQueryWrapper<AfterSaleTicket>()
                        .eq(AfterSaleTicket::getOrderId, orderId)
                        .orderByDesc(AfterSaleTicket::getCreatedAt))
                .stream().map(this::toVO).toList();
    }

    @Override
    public Set<Long> pendingOrderIds(List<Long> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return Set.of();
        }
        return ticketMapper.selectList(new LambdaQueryWrapper<AfterSaleTicket>()
                        .in(AfterSaleTicket::getOrderId, orderIds)
                        .eq(AfterSaleTicket::getStatus, "PENDING"))
                .stream().map(AfterSaleTicket::getOrderId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
    }

    /** 通知商家有新工单待处理 */
    private void notifyMerchant(Order order, AfterSaleTicket ticket, String typeText) {
        if (order.getMerchantId() == null) {
            return;
        }
        Merchant merchant = merchantMapper.selectById(order.getMerchantId());
        if (merchant == null || merchant.getUserId() == null) {
            return;
        }
        notificationService.create(merchant.getUserId(), "AFTER_SALE",
                "新的售后工单待处理",
                "订单 " + order.getOrderNo() + " 收到「" + typeText + "」售后工单（"
                        + ticket.getTicketNo() + "），预估金额 ¥"
                        + (ticket.getApplyAmount() == null ? "0.00" : ticket.getApplyAmount().toPlainString())
                        + "，请及时在商家后台核实。",
                "AFTER_SALE_NEW:" + ticket.getTicketNo(), "/merchant/orders");
    }

    /**
     * 预估退款金额：按行实付比例分摊（与 applyRefund 同口径，运费不退）。
     * 整单售后返回剩余实付。
     */
    private BigDecimal estimateRefund(Order order, OrderItem item, int quantity) {
        if (item == null) {
            return order.getPayAmount() == null ? BigDecimal.ZERO : order.getPayAmount();
        }
        List<OrderItem> allItems = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, order.getId()));
        BigDecimal goodsTotal = BigDecimal.ZERO;
        for (OrderItem it : allItems) {
            goodsTotal = goodsTotal.add(nz(it.getPrice()).multiply(BigDecimal.valueOf(nzInt(it.getQuantity()))));
        }
        BigDecimal lineGoods = nz(item.getPrice()).multiply(BigDecimal.valueOf(quantity));
        BigDecimal pay = nz(order.getPayAmount());
        if (goodsTotal.signum() <= 0) {
            return lineGoods.setScale(2, RoundingMode.HALF_UP);
        }
        // 比例不超过 1（历史部分退款后按剩余口径收敛）
        BigDecimal ratio = pay.divide(goodsTotal, 4, RoundingMode.HALF_UP);
        if (ratio.compareTo(BigDecimal.ONE) > 0) {
            ratio = BigDecimal.ONE;
        }
        return lineGoods.multiply(ratio).setScale(2, RoundingMode.HALF_UP).max(BigDecimal.ZERO);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /** 工单已占用的赔付额度：优先 refundDiff（实际赔付额），缺省回落到申请额 */
    private static BigDecimal ticketOccupiedAmount(AfterSaleTicket t) {
        return nz(t.getRefundDiff() != null ? t.getRefundDiff() : t.getApplyAmount());
    }

    /** 该明细已退款件数：只统计真正到账（REFUNDED）的退款单，驳回/在审不占用件数 */
    private int refundedQuantity(Long orderId, Long orderItemId) {
        List<OrderRefund> refunded = orderRefundMapper.selectList(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getOrderId, orderId)
                .eq(OrderRefund::getStatus, "REFUNDED"));
        if (refunded.isEmpty()) {
            return 0;
        }
        List<Long> refundIds = refunded.stream().map(OrderRefund::getId).collect(Collectors.toList());
        return orderRefundItemMapper.selectList(new LambdaQueryWrapper<OrderRefundItem>()
                        .in(OrderRefundItem::getRefundId, refundIds)
                        .eq(OrderRefundItem::getOrderItemId, orderItemId))
                .stream().mapToInt(i -> nzInt(i.getQuantity())).sum();
    }

    /** 该明细被在审/已赔售后工单占用的件数（缺重补差不退货，不占用件数） */
    private int occupiedAfterSaleQuantity(Long orderId, Long orderItemId) {
        // 走「行退款」通道的工单其件数已经算在 refundedQuantity 里，这里必须排除，
        // 否则同一件会被「已退」和「工单占用」各扣一次，可退件数被算成 0。
        Set<String> refundedNos = refundedRefundNos(orderId);
        return ticketMapper.selectList(new LambdaQueryWrapper<AfterSaleTicket>()
                        .eq(AfterSaleTicket::getOrderId, orderId)
                        .eq(AfterSaleTicket::getOrderItemId, orderItemId)
                        .in(AfterSaleTicket::getStatus, "PENDING", "REFUNDING", "REFUNDED")
                        .ne(AfterSaleTicket::getType, "WEIGHT"))
                .stream()
                .filter(t -> t.getRefundNo() == null || !refundedNos.contains(t.getRefundNo()))
                .mapToInt(t -> nzInt(t.getQuantity())).sum();
    }

    /** 该订单已到账的退款单号集合（用于区分「已退款件数」与「工单占用件数」） */
    private Set<String> refundedRefundNos(Long orderId) {
        return orderRefundMapper.selectList(new LambdaQueryWrapper<OrderRefund>()
                        .eq(OrderRefund::getOrderId, orderId)
                        .eq(OrderRefund::getStatus, "REFUNDED"))
                .stream().map(OrderRefund::getRefundNo)
                .filter(Objects::nonNull).collect(Collectors.toSet());
    }

    private static int nzInt(Integer v) {
        return v == null ? 0 : v;
    }

    private static String genTicketNo() {
        // AS + 毫秒时间戳 + 4 位随机大写：纯时间戳在并发同毫秒提交时会撞 uk_ticket_no，
        // 随机后缀保证并发插入唯一（售后申请为登录用户公开入口，高并发下必须可用）
        return "AS" + System.currentTimeMillis() % 10000000000L
                + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 4).toUpperCase();
    }

    private AfterSaleTicketVO toVO(AfterSaleTicket t) {
        AfterSaleTicketVO vo = new AfterSaleTicketVO();
        vo.setId(t.getId());
        vo.setTicketNo(t.getTicketNo());
        vo.setOrderNo(t.getOrderNo());
        vo.setOrderItemId(t.getOrderItemId());
        vo.setProductId(t.getProductId());
        vo.setProductName(t.getProductName());
        vo.setType(t.getType());
        vo.setTypeText(TYPE_TEXT.getOrDefault(t.getType(), t.getType()));
        vo.setReason(t.getReason());
        vo.setEvidenceUrls(t.getEvidenceUrls() == null || t.getEvidenceUrls().isBlank()
                ? List.of()
                : Arrays.stream(t.getEvidenceUrls().split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toList());
        vo.setQuantity(t.getQuantity());
        vo.setApplyAmount(t.getApplyAmount());
        vo.setSpecWeight(t.getSpecWeight());
        vo.setActualWeight(t.getActualWeight());
        vo.setRefundDiff(t.getRefundDiff());
        vo.setStatus(t.getStatus());
        vo.setStatusText(STATUS_TEXT.getOrDefault(t.getStatus(), t.getStatus()));
        vo.setAutoApproved(Integer.valueOf(1).equals(t.getAutoApproved()));
        vo.setRiskFlag(Integer.valueOf(1).equals(t.getRiskFlag()));
        vo.setRefundNo(t.getRefundNo());
        vo.setSlaDeadline(t.getSlaDeadline());
        vo.setHandleRemark(t.getHandleRemark());
        vo.setCreatedAt(t.getCreatedAt());
        vo.setHandledAt(t.getHandledAt());
        return vo;
    }
}
