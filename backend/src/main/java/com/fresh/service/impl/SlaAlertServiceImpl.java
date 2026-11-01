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

    @Override
    @Transactional
    public int scan() {
        LocalDateTime now = LocalDateTime.now();
        List<Order> atRisk = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getStatus, "SHIPPED")
                .isNotNull(Order::getExpectedArrivalTime)
                .lt(Order::getExpectedArrivalTime, now));
        int created = 0;
        for (Order o : atRisk) {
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
                    created++;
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
        Long count = slaAlertMapper.selectCount(new LambdaQueryWrapper<SlaAlert>()
                .eq(SlaAlert::getMerchantId, merchantIdOf(userId))
                .eq(SlaAlert::getStatus, "PENDING"));
        return count == null ? 0 : count.intValue();
    }

    @Override
    @Transactional
    public void handle(Long alertId) {
        int rows = slaAlertMapper.update(null, new LambdaUpdateWrapper<SlaAlert>()
                .eq(SlaAlert::getId, alertId)
                .eq(SlaAlert::getStatus, "PENDING")
                .set(SlaAlert::getStatus, "HANDLED")
                .set(SlaAlert::getHandledAt, LocalDateTime.now()));
        if (rows == 0) {
            throw new BizException("告警不存在或已处理");
        }
    }

    /**
     * 商家处理自己的告警。id 来自路径参数，必须叠加 merchantId 归属条件，
     * 否则商家 A 可以拿 B 的告警 id 直接处置（IDOR）。
     */
    @Override
    @Transactional
    public void handleForMerchant(Long alertId, Long userId) {
        int rows = slaAlertMapper.update(null, new LambdaUpdateWrapper<SlaAlert>()
                .eq(SlaAlert::getId, alertId)
                .eq(SlaAlert::getMerchantId, merchantIdOf(userId))
                .eq(SlaAlert::getStatus, "PENDING")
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
        if (order != null) {
            vo.setReceiverName(order.getReceiverName());
            vo.setReceiverPhone(order.getReceiverPhone());
        }
        vo.setExpectedArrivalTime(a.getExpectedArrivalTime());
        vo.setOverdueMinutes(a.getOverdueMinutes());
        vo.setStatus(a.getStatus());
        vo.setCreatedAt(a.getCreatedAt());
        vo.setHandledAt(a.getHandledAt());
        return vo;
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
