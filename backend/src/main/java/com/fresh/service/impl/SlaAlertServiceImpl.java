package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.alert.AlertDispatcher;
import com.fresh.alert.AlertMessage;
import com.fresh.common.BizException;
import com.fresh.dto.SlaAlertVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.SlaAlert;
import com.fresh.entity.User;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.SlaAlertMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.SlaAlertService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * SLA 超时告警服务实现。
 *
 * <p>D4 履约承诺分层：超时不止「告警给商家」，还向用户<b>主动赔付配送费</b>——
 * 承诺超时即赔，无需用户申请。赔付挂在首次告警生成上（告警一单一条），
 * 天然幂等：只有第一次扫描发现超时才赔一次。</p>
 */
@Service
public class SlaAlertServiceImpl implements SlaAlertService {

    @Autowired
    private SlaAlertMapper slaAlertMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private AlertDispatcher alertDispatcher;
    @Autowired
    private com.fresh.service.OrderService orderService;
    @Autowired
    private com.fresh.service.NotificationService notificationService;
    @Autowired
    private com.fresh.mapper.OrderItemMapper orderItemMapper;
    @Autowired
    private com.fresh.service.CouponService couponService;
    @Autowired
    private com.fresh.service.FulfillmentSlaService fulfillmentSlaService;

    /** 超时自动退配送费开关（D4 主动赔，默认开） */
    @Value("${sla.auto-compensate:true}")
    private boolean autoCompensate;

    /** 单轮最多扫描订单数，避免积压时一轮跑超锁 TTL 或长事务 */
    @Value("${sla.alert.batch-size:500}")
    private int batchSize;

    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    @Override
    public int scan() {
        LocalDateTime now = LocalDateTime.now();
        List<Order> atRisk = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getStatus, "SHIPPED")
                .isNotNull(Order::getExpectedArrivalTime)
                .lt(Order::getExpectedArrivalTime, now)
                .orderByAsc(Order::getExpectedArrivalTime)
                .last("limit " + Math.max(1, batchSize)));
        // 逐单独立事务（REQUIRES_NEW）：单条订单的告警/赔付失败只回滚该单，
        // 不再把整轮扫描一起回滚——否则一条脏数据会永久卡住所有超时单的赔付。
        org.springframework.transaction.support.TransactionTemplate perOrder = null;
        if (transactionManager != null) {
            perOrder = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
            perOrder.setPropagationBehavior(
                    org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        }
        int created = 0;
        for (Order o : atRisk) {
            try {
                final org.springframework.transaction.support.TransactionTemplate tx = perOrder;
                Integer c = tx == null
                        ? (handleOrder(o, now) ? 1 : 0)
                        : tx.execute(status -> handleOrder(o, now) ? 1 : 0);
                if (c != null && c == 1) {
                    created++;
                }
            } catch (Exception e) {
                org.slf4j.LoggerFactory.getLogger(SlaAlertServiceImpl.class)
                        .warn("SLA 单订单处理失败（已回滚该单，不影响其余订单）: orderId={}, orderNo={}",
                                o.getId(), o.getOrderNo(), e);
            }
        }
        return created;
    }

    /** 单订单的告警生成与超时赔付（在独立事务内执行）。返回是否新建了告警。 */
    private boolean handleOrder(Order o, LocalDateTime now) {
        boolean created = false;
        long overdue = Duration.between(o.getExpectedArrivalTime(), now).toMinutes();
        // 一单一条告警：已存在（无论是否已处理）则本轮不再新建
        Long existed = slaAlertMapper.selectCount(new LambdaQueryWrapper<SlaAlert>()
                .eq(SlaAlert::getOrderId, o.getId()));
        if (existed == null || existed == 0) {
            SlaAlert alert = new SlaAlert();
            alert.setOrderId(o.getId());
            alert.setOrderNo(o.getOrderNo());
            alert.setMerchantId(o.getMerchantId());
            alert.setExpectedArrivalTime(o.getExpectedArrivalTime());
            alert.setOverdueMinutes(overdue);
            alert.setStatus("PENDING");
            try {
                slaAlertMapper.insert(alert);
                created = true;
                // 经告警派发器扇出（站内信为底座；短信/邮件通道启用后随白名单扇出，联系方式取自账号档案）
                // 旁路能力：任何异常都不影响告警生成
                try {
                    Merchant m = merchantMapper.selectById(o.getMerchantId());
                    if (m != null && m.getUserId() != null) {
                        User owner = userMapper.selectById(m.getUserId());
                        alertDispatcher.dispatch(AlertMessage.builder()
                                .eventKey("SLA_ALERT:" + o.getId())
                                .eventType("SLA_ALERT")
                                .targetUserId(m.getUserId())
                                .merchantId(o.getMerchantId())
                                .phone(owner == null ? null : owner.getPhone())
                                .email(owner == null ? null : owner.getEmail())
                                .title("订单履约超时提醒")
                                .content("订单 " + o.getOrderNo() + " 已超预计送达 "
                                        + overdue + " 分钟，请及时跟进配送")
                                .link("/merchant/orders")
                                .build());
                    }
                } catch (Exception ignored) {
                    // 通知失败不影响告警
                }
            } catch (DuplicateKeyException ignored) {
                // 并发扫描（多实例定时任务 + 管理员手动 scan）下唯一键兜底：他实例已生成告警。
                // 赔付不再挂在这个分支上，改由 compensateFreight 自己的幂等闸门把关。
            }
        }
        // D4 超时主动赔：赔付与告警解耦。以前只有「本次新建告警」才赔，于是告警已存在的单
        // （播种锚点单、上一轮已告警的单）永远拿不到「超时必赔」承诺的配送费；
        // 现在按赔付通知 bizNo 独立判存，重复扫描不会二次退钱。
        if (autoCompensate) {
            compensateFreight(o, overdue);
            // 满额免运费的单没有配送费可退，「超时必赔」不能就此落空：改发同额补偿券
            compensateFreeFreightCoupon(o, overdue);
            // P1-2 履约承诺分层：超过品类承诺时效（叶菜12h/冰鲜水果24h/冻品48h）的「硬超时」追加补偿券
            compensateCoupon(o, overdue);
        }
        return created;
    }

    /** 超时主动退配送费（freightAmount>0 时），失败不影响告警主流程 */
    private void compensateFreight(Order o, Long overdueMinutes) {
        try {
            BigDecimal freight = o.getFreightAmount();
            if (freight == null || freight.compareTo(BigDecimal.ZERO) <= 0) {
                return;
            }
            // 赔付幂等闸门：赔付通知本身就是「已赔过」的凭据，先判存再退钱，
            // 使赔付不再依赖「本次是否新建告警」。
            if (notificationService.existsByBizNo("SLA_COMPENSATE:" + o.getId())) {
                return;
            }
            String reason = "【履约超时主动赔】订单超预计送达 " + overdueMinutes + " 分钟，配送费自动退回";
            String refundNo = orderService.compensate(o.getUserId(), o.getOrderNo(), reason, freight);
            notificationService.create(o.getUserId(), "SLA",
                    "履约超时，配送费已自动退回",
                    "订单 " + o.getOrderNo() + " 超预计送达 " + overdueMinutes
                            + " 分钟，按「超时必赔」承诺已自动退还配送费 ¥" + freight.toPlainString()
                            + "（单号 " + refundNo + "），无需申请，请注意查收。",
                    "SLA_COMPENSATE:" + o.getId(), "/order/" + o.getOrderNo());
        } catch (Exception e) {
            // 主动赔失败不阻断告警：商家仍会收到催办，人工兜底
        }
    }

    /**
     * 免运费单软超时兑付：满 49 免运费（order.free.freight.threshold）后 freightAmount=0，
     * compensateFreight 因「无额可退」直接返回，于是「超时必赔」承诺对绝大多数生鲜单永久空转
     * （播种锚点单 FDEMO0001SHIP 正是这种：超时 135 分钟、零退款、零通知）。
     * 对齐竞品「晚到必赔=赔券」口径改发补偿券；券码前缀 SLAFF- 与硬超时的 SLA- 分档，互不侵占幂等闸门。
     */
    private void compensateFreeFreightCoupon(Order o, Long overdueMinutes) {
        try {
            BigDecimal freight = o.getFreightAmount();
            if (freight != null && freight.compareTo(BigDecimal.ZERO) > 0) {
                return; // 有配送费的单走原路退回，不再叠这一档
            }
            if (notificationService.existsByBizNo("SLA_FREEFREIGHT_COMP:" + o.getId())) {
                return;
            }
            int granted = couponService.grantCompensation(o.getUserId(), o.getId(), "FREEFREIGHT");
            if (granted == 1) {
                notificationService.create(o.getUserId(), "SLA",
                        "履约超时，补偿券已发放",
                        "订单 " + o.getOrderNo() + " 超预计送达 " + overdueMinutes
                                + " 分钟；本单免运费、无可退配送费，按「超时必赔」承诺改发「履约超时补偿券」一张"
                                + "（无门槛可用，已放入你的券包），无需申请。",
                        "SLA_FREEFREIGHT_COMP:" + o.getId(), "/profile");
            } else if (granted == -1) {
                org.slf4j.LoggerFactory.getLogger(SlaAlertServiceImpl.class)
                        .warn("[SLA免运费补偿] 模板 SLA_TIMEOUT_COMP 缺失，订单 {} 未发补偿券", o.getOrderNo());
            }
        } catch (Exception ignored) {
            // 免运费档赔付失败不阻断告警主流程
        }
    }

    /**
     * P1-2 硬超时补偿券：超时超出品类承诺时效才追加（普通超时只退配送费）。
     * 幂等：券侧 couponCode=SLA-{orderId}-{}、通知侧 bizNo=SLA_COUPON:{orderId} 双闸门；失败不影响告警主流程。
     */
    private void compensateCoupon(Order o, Long overdueMinutes) {
        try {
            int promisedHours = orderItemMapper.selectList(
                            new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.fresh.entity.OrderItem>()
                                    .eq(com.fresh.entity.OrderItem::getOrderId, o.getId()))
                    .stream()
                    .map(com.fresh.entity.OrderItem::getFreshnessLevel)
                    .filter(java.util.Objects::nonNull)
                    .mapToInt(fulfillmentSlaService::promisedHours)
                    .max()
                    .orElse(24);
            if (overdueMinutes == null || overdueMinutes <= promisedHours * 60L) {
                return; // 软超时（承诺时效内）：已退运费，不发补偿券
            }
            int granted = couponService.grantCompensation(o.getUserId(), o.getId());
            if (granted == 1) {
                notificationService.create(o.getUserId(), "SLA",
                        "履约超时补偿券已发放",
                        "订单 " + o.getOrderNo() + " 超预计送达 " + overdueMinutes
                                + " 分钟，已超出 " + promisedHours + " 小时的品类履约承诺；在已兑付的超时补偿之外，"
                                + "额外发放「履约超时补偿券」一张（¥5 无门槛，30 天有效），已放入你的券包。",
                        "SLA_COUPON:" + o.getId(), "/profile");
            } else if (granted == -1) {
                // 模板缺失：运维信号，人工补种子（不抛异常阻断告警）
                org.slf4j.LoggerFactory.getLogger(SlaAlertServiceImpl.class)
                        .warn("[SLA补偿券] 模板 SLA_TIMEOUT_COMP 缺失，订单 {} 未发补偿券", o.getOrderNo());
            }
        } catch (Exception ignored) {
            // 补偿券失败不阻断告警主流程
        }
    }

    @Override
    public List<SlaAlertVO> merchantList(Long userId, String status) {
        return list(merchantIdOf(userId), status);
    }

    @Override
    public List<SlaAlertVO> platformList(String status) {
        return list(null, status);
    }

    @Override
    public int merchantPendingCount(Long userId) {
        // 已责令（URGED）对商家同样是待办：平台责令后商家要接力处理
        Long count = slaAlertMapper.selectCount(new LambdaQueryWrapper<SlaAlert>()
                .eq(SlaAlert::getMerchantId, merchantIdOf(userId))
                .in(SlaAlert::getStatus, "PENDING", "URGED"));
        return count == null ? 0 : count.intValue();
    }

    /**
     * 平台处理闭环（对齐平台介入工单的「处理方式 + 处理说明 + 真实副作用」）：
     * <ul>
     *   <li>URGE 责令商家限时处理：PENDING → URGED，商家收到 24h 限时通知，
     *       商家在己端处理完成后标记已处理（状态机接力）；</li>
     *   <li>COMPENSATE 平台主动赔付：重跑「超时必赔」链路（退配送费/免运费补偿券/硬超时补偿券，
     *       三条幂等闸门保证不重复扣付），完结告警并知会商家；</li>
     *   <li>CLOSE 关闭告警：误报或订单已恢复履约，纯标记。</li>
     * </ul>
     */
    @Override
    @Transactional
    public String handle(Long alertId, String action, String remark, Long adminUserId) {
        String act = action == null ? "" : action.trim().toUpperCase();
        if (!java.util.Set.of("URGE", "COMPENSATE", "CLOSE").contains(act)) {
            throw new BizException("无效的处理方式");
        }
        SlaAlert alert = slaAlertMapper.selectById(alertId);
        if (alert == null) {
            throw new BizException("告警不存在");
        }
        String status = alert.getStatus();
        if ("URGE".equals(act) && !"PENDING".equals(status)) {
            throw new BizException("仅待处理的告警可责令商家，当前状态：" + statusText(status));
        }
        if (!"PENDING".equals(status) && !"URGED".equals(status)) {
            throw new BizException("该告警已处理完成，请勿重复操作");
        }
        String note = remark == null ? "" : remark.trim();
        // 处理说明下限对齐平台工单：责令/赔付 ≥2 字、关闭必须给出充分理由 ≥4 字
        int minLen = "CLOSE".equals(act) ? 4 : 2;
        if (note.length() < minLen) {
            throw new BizException("请填写处理说明（至少 " + minLen + " 个字），处理留痕会同步给商家");
        }
        String opName = operatorName(adminUserId);

        if ("URGE".equals(act)) {
            int rows = slaAlertMapper.update(null, new LambdaUpdateWrapper<SlaAlert>()
                    .eq(SlaAlert::getId, alertId)
                    .eq(SlaAlert::getStatus, status)
                    .set(SlaAlert::getStatus, "URGED")
                    .set(SlaAlert::getHandleAction, act)
                    .set(SlaAlert::getHandleRemark, note)
                    .set(SlaAlert::getHandledBy, opName));
            if (rows == 0) {
                throw new BizException("告警状态已变更，请刷新后重试");
            }
            notifyMerchant(alert, "平台责令限时处理",
                    "订单 " + alert.getOrderNo() + " 已超预计送达 " + alert.getOverdueMinutes()
                            + " 分钟，平台责令你店在 24 小时内联系用户并处理：" + note
                            + "。处理后请在商家端 SLA 告警页标记完成，逾期平台将直接赔付并计入履约考核。",
                    "SLA_URGE:" + alert.getId(), "/merchant/sla-alerts");
            return "已责令商家限时处理，商家会收到站内通知";
        }

        if ("COMPENSATE".equals(act)) {
            Order order = orderMapper.selectById(alert.getOrderId());
            if (order == null) {
                throw new BizException("关联订单不存在，无法执行赔付，请改为关闭告警");
            }
            // 已取消/未支付订单无「履约中」语义且赔付链路会污染事务：明确拒绝，引导走关闭告警
            // 注意：Set.of()/Map.of() 建的不可变集合连 null 键都不允许查（contains(null)、
            // getOrDefault(null,..) 都直接 NPE），历史告警里订单状态为空是有的，不能因此打挂接口
            String st = order.getStatus();
            if (st == null || !java.util.Set.of("PAID", "SHIPPED", "DELIVERED", "COMPLETED").contains(st)) {
                throw new BizException("订单当前状态为「" + orderStatusText(st)
                        + "」，无法执行赔付，请改为关闭告警");
            }
            // 赔付前三条幂等闸门状态：赔付链路以「通知 bizNo 存在」为已赔凭据
            boolean freightDone = notificationService.existsByBizNo("SLA_COMPENSATE:" + order.getId());
            boolean freeFreightDone = notificationService.existsByBizNo("SLA_FREEFREIGHT_COMP:" + order.getId());
            boolean couponDone = notificationService.existsByBizNo("SLA_COUPON:" + order.getId());
            // 重跑「超时必赔」链路：内部幂等，已赔过的档位自动跳过，不会重复扣付
            compensateFreight(order, alert.getOverdueMinutes());
            compensateFreeFreightCoupon(order, alert.getOverdueMinutes());
            compensateCoupon(order, alert.getOverdueMinutes());
            StringBuilder summary = new StringBuilder();
            if (!freightDone && notificationService.existsByBizNo("SLA_COMPENSATE:" + order.getId())) {
                summary.append("配送费 ¥").append(order.getFreightAmount() == null ? "0"
                        : order.getFreightAmount().toPlainString()).append("已原路退回；");
            }
            if (!freeFreightDone && notificationService.existsByBizNo("SLA_FREEFREIGHT_COMP:" + order.getId())) {
                summary.append("免运费单改发履约补偿券；");
            }
            if (!couponDone && notificationService.existsByBizNo("SLA_COUPON:" + order.getId())) {
                summary.append("硬超时追加补偿券；");
            }
            String result;
            if (summary.length() == 0) {
                // 三个闸门全部已存在：此前的自动赔付已覆盖，如实告知，不造假「已赔付」
                result = "该订单的「超时必赔」此前已由系统自动兑付（幂等闸门拦截，未重复赔付）";
            } else {
                result = "平台赔付完成：" + summary.substring(0, summary.length() - 1);
                notifyMerchant(alert, "平台已主动赔付用户",
                        "订单 " + alert.getOrderNo() + " 履约超时，平台已按「超时必赔」承诺向用户赔付（"
                                + note + "），费用计入平台履约赔付，请注意后续履约时效。",
                        "SLA_RESULT:" + alert.getId(), "/merchant/sla-alerts");
            }
            finish(alertId, act, note, opName);
            return result;
        }

        // CLOSE
        finish(alertId, act, note, opName);
        return "告警已关闭";
    }

    /** 完结告警（COMPENSATE/CLOSE 共用）：PENDING/URGED → HANDLED */
    private void finish(Long alertId, String action, String remark, String opName) {
        int rows = slaAlertMapper.update(null, new LambdaUpdateWrapper<SlaAlert>()
                .eq(SlaAlert::getId, alertId)
                .in(SlaAlert::getStatus, "PENDING", "URGED")
                .set(SlaAlert::getStatus, "HANDLED")
                .set(SlaAlert::getHandleAction, action)
                .set(SlaAlert::getHandleRemark, remark)
                .set(SlaAlert::getHandledBy, opName)
                .set(SlaAlert::getHandledAt, LocalDateTime.now()));
        if (rows == 0) {
            throw new BizException("告警状态已变更，请刷新后重试");
        }
    }

    /** 给告警所属商家发站内通知（bizNo 按事件区分，避免幂等吞掉后续通知） */
    private void notifyMerchant(SlaAlert alert, String title, String content, String bizNo, String link) {
        try {
            Merchant m = merchantMapper.selectById(alert.getMerchantId());
            if (m == null || m.getUserId() == null) {
                return;
            }
            notificationService.create(m.getUserId(), "SLA", title, content, bizNo, link);
        } catch (Exception ignored) {
            // 通知失败不影响处理主流程
        }
    }

    private String operatorName(Long adminUserId) {
        if (adminUserId == null) {
            return "平台管理员";
        }
        User admin = userMapper.selectById(adminUserId);
        if (admin == null) {
            return "管理员" + adminUserId;
        }
        return admin.getNickname() != null && !admin.getNickname().isBlank()
                ? admin.getNickname() : admin.getUsername();
    }

    private String statusText(String status) {
        return switch (status == null ? "" : status) {
            case "PENDING" -> "待处理";
            case "URGED" -> "已责令商家";
            case "HANDLED" -> "已处理";
            default -> status;
        };
    }

    /**
     * 商家处理自己的告警。id 来自路径参数，必须叠加 merchantId 归属条件，
     * 否则商家 A 可以拿 B 的告警 id 直接处置（IDOR）。
     */
    @Override
    @Transactional
    public void handleForMerchant(Long alertId, Long userId) {
        // 平台责令（URGED）的告警同样由商家处理后完结——状态机接力闭环
        int rows = slaAlertMapper.update(null, new LambdaUpdateWrapper<SlaAlert>()
                .eq(SlaAlert::getId, alertId)
                .eq(SlaAlert::getMerchantId, merchantIdOf(userId))
                .in(SlaAlert::getStatus, "PENDING", "URGED")
                .set(SlaAlert::getStatus, "HANDLED")
                .set(SlaAlert::getHandledAt, LocalDateTime.now()));
        if (rows == 0) {
            throw new BizException("告警不存在或已处理");
        }
    }

    private List<SlaAlertVO> list(Long merchantId, String status) {
        LambdaQueryWrapper<SlaAlert> wrapper = new LambdaQueryWrapper<SlaAlert>()
                .orderByDesc(SlaAlert::getCreatedAt);
        if (merchantId != null) {
            wrapper.eq(SlaAlert::getMerchantId, merchantId);
        }
        if (status != null && !status.isBlank()) {
            wrapper.eq(SlaAlert::getStatus, status);
        }
        wrapper.last("limit 200");
        List<SlaAlert> alerts = slaAlertMapper.selectList(wrapper);
        Map<Long, Order> orders = ordersOf(alerts);
        return alerts.stream().map(a -> toVO(a, orders.get(a.getOrderId()))).toList();
    }

    /** 批量取告警对应订单，避免逐条查询；联系人电话仅供商家发起联系 */
    private Map<Long, Order> ordersOf(List<SlaAlert> alerts) {
        List<Long> orderIds = alerts.stream()
                .map(SlaAlert::getOrderId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (orderIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return orderMapper.selectBatchIds(orderIds).stream()
                .collect(Collectors.toMap(Order::getId, Function.identity(), (a, b) -> a));
    }

    private SlaAlertVO toVO(SlaAlert a, Order order) {
        SlaAlertVO vo = new SlaAlertVO();
        vo.setId(a.getId());
        vo.setOrderId(a.getOrderId());
        vo.setOrderNo(a.getOrderNo());
        vo.setMerchantId(a.getMerchantId());
        vo.setHandleAction(a.getHandleAction());
        vo.setHandleRemark(a.getHandleRemark());
        vo.setHandledBy(a.getHandledBy());
        if (order != null) {
            vo.setReceiverName(com.fresh.common.PrivacyMask.maskName(order.getReceiverName()));
            vo.setReceiverPhone(com.fresh.common.PrivacyMask.maskPhone(order.getReceiverPhone()));
            vo.setOrderStatus(order.getStatus());
            vo.setOrderStatusText(orderStatusText(order.getStatus()));
        }
        vo.setExpectedArrivalTime(a.getExpectedArrivalTime());
        vo.setOverdueMinutes(a.getOverdueMinutes());
        vo.setStatus(a.getStatus());
        vo.setCreatedAt(a.getCreatedAt());
        vo.setHandledAt(a.getHandledAt());
        return vo;
    }

    /** 状态文案取值：统一走运营词典（待发货/配送中/已送达），与管理端其他视图同源 */
    private static String orderStatusText(String status) {
        return com.fresh.common.OrderStatusText.opsText(status);
    }

    private Long merchantIdOf(Long userId) {
        Merchant merchant = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getUserId, userId).last("limit 1"));
        if (merchant == null) {
            throw new BizException("商家不存在");
        }
        return merchant.getId();
    }
}
