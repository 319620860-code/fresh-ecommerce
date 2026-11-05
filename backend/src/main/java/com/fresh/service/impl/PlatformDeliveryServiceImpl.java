package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.entity.LogisticsTrace;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.PlatformShipment;
import com.fresh.mapper.LogisticsTraceMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PlatformShipmentMapper;
import com.fresh.service.ColdChainService;
import com.fresh.service.NotificationService;
import com.fresh.service.PlatformDeliveryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 平台运力对接实现（mock 达达）。
 *
 * <p><b>状态机纪律</b>：平台骑手取货 = 与商家发货完全同一状态机（CAS PAID→SHIPPED +
 * shipTime + 冷链运单号 + 「已发货/运输中」轨迹 + SHIPPED: 站内信），不另建第二套配送状态机；
 * 取货后的运输轨迹与送达（DELIVERED）由 {@code LogisticsServiceImpl.autoProgress} 既有任务推进，
 * 本类只补「平台侧代替商家完成发货」这一步。</p>
 *
 * <p><b>演示与降级</b>：{@code delivery.platform-enabled=false} 时发单一律失败，
 * 用于验证「平台运力不可用 → 自动降级自有运力调度引擎」的兜底闭环；
 * 取货延迟（{@code delivery.platform-pickup-delay-seconds}，默认 60s）模拟平台调度+到店取货耗时。</p>
 */
@Service
public class PlatformDeliveryServiceImpl implements PlatformDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(PlatformDeliveryServiceImpl.class);

    /** mock 平台骑手池：真实平台由运力池指派，这里用固定池保证演示可复现（按 orderId 取模） */
    private static final String[] RIDER_NAMES = {"王强", "李海涛", "周斌", "吴俊杰", "郑凯"};
    private static final String RIDER_PHONE_PREFIX = "139";

    @Autowired
    private PlatformShipmentMapper shipmentMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private LogisticsTraceMapper traceMapper;
    @Autowired
    private NotificationService notificationService;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private ColdChainService coldChainService;

    /** 平台运力总开关：false 模拟平台不可用（验证降级兜底闭环） */
    @Value("${delivery.platform-enabled:true}")
    private boolean platformEnabled;

    /** 发单到平台骑手取货的延迟（秒）：模拟平台调度 + 骑手到店取货 */
    @Value("${delivery.platform-pickup-delay-seconds:60}")
    private int pickupDelaySeconds;

    @Override
    public void dispatch(Order order) {
        if (!platformEnabled) {
            throw new PlatformDeliveryException("平台运力暂不可用（模拟）");
        }
        String riderName = RIDER_NAMES[(int) (Math.abs(order.getId()) % RIDER_NAMES.length)];
        String riderPhone = RIDER_PHONE_PREFIX + String.format("%08d", 10000000 + ThreadLocalRandom.current().nextInt(89999999));
        PlatformShipment shipment = new PlatformShipment();
        shipment.setOrderId(order.getId());
        shipment.setOrderNo(order.getOrderNo());
        shipment.setMerchantId(order.getMerchantId());
        shipment.setPlatformNo("DD" + order.getOrderNo());
        shipment.setRiderName(riderName);
        shipment.setRiderPhone(riderPhone);
        shipment.setStatus("DISPATCHED");
        shipment.setDispatchedAt(LocalDateTime.now());
        shipmentMapper.insert(shipment);
        // 订单回写平台快照（精准 set，避免整对象 update 覆盖并发变更）
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getPlatformShipNo, shipment.getPlatformNo())
                .set(Order::getPlatformRider, riderName + " " + riderPhone));
        log.info("平台发单成功 orderNo={} platformNo={} rider={}", order.getOrderNo(),
                shipment.getPlatformNo(), riderName);
    }

    @Override
    public int advance() {
        int advanced = 0;
        // 1) 已到取货时间的发单：平台骑手到店取货 → 订单发货（与商家发货同一状态机）
        LocalDateTime deadline = LocalDateTime.now().minusSeconds(Math.max(0, pickupDelaySeconds));
        List<PlatformShipment> due = shipmentMapper.selectList(new LambdaQueryWrapper<PlatformShipment>()
                .eq(PlatformShipment::getStatus, "DISPATCHED")
                .le(PlatformShipment::getDispatchedAt, deadline));
        for (PlatformShipment shipment : due) {
            if (pickup(shipment)) {
                advanced++;
            }
        }
        // 2) 已取货运单：订单送达（DELIVERED，由物流模拟任务推进）后回写流水
        List<PlatformShipment> picked = shipmentMapper.selectList(new LambdaQueryWrapper<PlatformShipment>()
                .eq(PlatformShipment::getStatus, "PICKED_UP"));
        for (PlatformShipment shipment : picked) {
            Order order = orderMapper.selectById(shipment.getOrderId());
            if (order != null && "DELIVERED".equals(order.getStatus())) {
                shipmentMapper.update(null, new LambdaUpdateWrapper<PlatformShipment>()
                        .eq(PlatformShipment::getId, shipment.getId())
                        .eq(PlatformShipment::getStatus, "PICKED_UP")
                        .set(PlatformShipment::getStatus, "DELIVERED")
                        .set(PlatformShipment::getDeliveredAt, LocalDateTime.now()));
            }
        }
        return advanced;
    }

    /**
     * 平台骑手取货：CAS PAID→SHIPPED（防与用户取消/退款审核并发双写），
     * 写冷链运单号与轨迹、发 SHIPPED 站内信——口径与商家发货（LogisticsServiceImpl.ship）一致。
     */
    private boolean pickup(PlatformShipment shipment) {
        Order order = orderMapper.selectById(shipment.getOrderId());
        if (order == null || !"PAID".equals(order.getStatus())) {
            // 订单已被取消/退款：运单作废，避免僵尸流转
            shipmentMapper.update(null, new LambdaUpdateWrapper<PlatformShipment>()
                    .eq(PlatformShipment::getId, shipment.getId())
                    .eq(PlatformShipment::getStatus, "DISPATCHED")
                    .set(PlatformShipment::getStatus, "FAILED")
                    .set(PlatformShipment::getFailReason, "订单已取消或状态变更，平台运单作废"));
            return false;
        }
        // 冷链超温兜底：与商家发货（LogisticsServiceImpl.ship）同口径。
        // 温控未恢复时不推进状态、运单保持 DISPATCHED（下一轮自动重试），
        // 否则平台运力会绕过超温拦截，把脱冷商品送出。
        if (!coldChainPass(order)) {
            log.warn("平台骑手取货被冷链温控拦截，暂缓发货 orderNo={}", order.getOrderNo());
            return false;
        }
        boolean coldChain = "COLD_CHAIN".equals(order.getDeliveryType());
        LocalDateTime now = LocalDateTime.now();
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, "PAID")
                .set(Order::getStatus, "SHIPPED")
                .set(Order::getShipTime, now)
                .set(coldChain, Order::getWaybillNo, "CC" + order.getOrderNo()));
        if (rows == 0) {
            return false;
        }
        addTrace(order.getId(), "骑手已取货",
                "平台骑手 " + shipment.getRiderName() + " 已到店取货，配送中",
                "门店仓", coldChain ? new BigDecimal("4.0") : null);
        shipmentMapper.update(null, new LambdaUpdateWrapper<PlatformShipment>()
                .eq(PlatformShipment::getId, shipment.getId())
                .eq(PlatformShipment::getStatus, "DISPATCHED")
                .set(PlatformShipment::getStatus, "PICKED_UP")
                .set(PlatformShipment::getPickedAt, now));
        // 发货触达与商家发货同口径（bizNo 以订单号幂等）
        notificationService.create(order.getUserId(), "ORDER", "商品已发货",
                "订单 " + order.getOrderNo() + " 已由平台骑手取货配送，可在订单详情查看物流轨迹。",
                "SHIPPED:" + order.getOrderNo(), "/order/" + order.getOrderNo());
        log.info("平台骑手取货发货 orderNo={} rider={}", order.getOrderNo(), shipment.getRiderName());
        return true;
    }

    /** 冷链温控校验：超温返回 false（本次跳过取货，温控恢复后由下一轮重试）。 */
    private boolean coldChainPass(Order order) {
        List<Long> productIds = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, order.getId()))
                .stream().map(OrderItem::getProductId).toList();
        if (productIds.isEmpty()) {
            return true;
        }
        try {
            coldChainService.assertShippable(order.getId(), productIds);
            return true;
        } catch (BizException e) {
            return false;
        }
    }

    private void addTrace(Long orderId, String node, String description, String location, BigDecimal coldTemp) {
        LogisticsTrace trace = new LogisticsTrace();
        trace.setOrderId(orderId);
        trace.setNode(node);
        trace.setDescription(description);
        trace.setLocation(location);
        trace.setColdTemp(coldTemp);
        trace.setTraceTime(LocalDateTime.now());
        traceMapper.insert(trace);
    }
}
