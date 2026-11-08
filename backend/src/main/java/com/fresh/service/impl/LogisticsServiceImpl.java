package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.common.ScheduledLocked;
import com.fresh.dto.LogisticsTraceVO;
import com.fresh.entity.LogisticsTrace;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.OrderRefund;
import com.fresh.entity.OrderRefundItem;
import com.fresh.mapper.LogisticsTraceMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.OrderRefundItemMapper;
import com.fresh.mapper.OrderRefundMapper;
import com.fresh.service.ColdChainService;
import com.fresh.service.LogisticsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class LogisticsServiceImpl implements LogisticsService {

    @Autowired
    private LogisticsTraceMapper traceMapper;

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private OrderItemMapper orderItemMapper;

    @Autowired
    private OrderRefundMapper orderRefundMapper;

    @Autowired
    private OrderRefundItemMapper orderRefundItemMapper;

    @Autowired
    private ColdChainService coldChainService;

    @Autowired
    private com.fresh.service.NotificationService notificationService;

    @Autowired
    private com.fresh.mapper.RiderMapper riderMapper;

    /**
     * 商家归属校验（防横向越权）：MERCHANT 只能操作本店铺订单，ADMIN 不受限。
     */
    private void assertOwnership(Order order, Long operatorUserId, String operatorRole) {
        if ("ADMIN".equals(operatorRole)) {
            return;
        }
        if ("RIDER".equals(operatorRole)) {
            // 骑手只能操作挂在自己名下的订单：越权改派他人订单等于替别人确认送达
            com.fresh.entity.Rider rider = riderMapper.selectOne(
                    new LambdaQueryWrapper<com.fresh.entity.Rider>()
                            .eq(com.fresh.entity.Rider::getUserId, operatorUserId).last("limit 1"));
            if (rider == null || !rider.getId().equals(order.getRiderId())) {
                throw new BizException("该订单不在你的配送任务中");
            }
            return;
        }
        Merchant m = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getUserId, operatorUserId).last("limit 1"));
        if (m == null || !m.getId().equals(order.getMerchantId())) {
            throw new BizException("无权操作该订单");
        }
    }

    /**
     * 骑手接单留痕：只写轨迹，不推进状态机（取货=发货、送达=配送推进，
     * 仍走 {@link #ship} / {@link #simulateNext}，避免出现第二套配送状态机）。
     */
    @Override
    public void riderAccept(String orderNo, Long operatorUserId) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        assertOwnership(order, operatorUserId, "RIDER");
        if (!com.fresh.algorithm.RiderCapacity.isOccupying(order.getStatus())) {
            throw new BizException("订单当前状态无需配送");
        }
        Set<String> nodes = existingNodes(order.getId());
        if (nodes.contains("骑手已接单")) {
            return; // 幂等：重复接单不重复留痕
        }
        addTrace(order.getId(), "骑手已接单", "骑手已接单，正在前往取货", null, null);
    }

    @Override
    public List<LogisticsTraceVO> listByOrderId(Long orderId) {
        return traceMapper.selectList(new LambdaQueryWrapper<LogisticsTrace>()
                        .eq(LogisticsTrace::getOrderId, orderId)
                        .orderByAsc(LogisticsTrace::getTraceTime)
                        .orderByAsc(LogisticsTrace::getId))
                .stream().map(this::toVO).toList();
    }

    @Override
    public void ship(String orderNo, Long operatorUserId, String operatorRole) {
        if (!"MERCHANT".equals(operatorRole) && !"ADMIN".equals(operatorRole) && !"RIDER".equals(operatorRole)) {
            throw new BizException("仅商家、平台管理员或承配骑手可执行发货");
        }
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        assertOwnership(order, operatorUserId, operatorRole);
        // 平台运力订单由平台自动履约（支付即发单，PlatformDeliveryTask 自动推进取货/送达），
        // 商家手动发货会抢跑平台状态机（PAID→SHIPPED 被抢占后平台流转语义错乱），必须拦截
        if ("PLATFORM".equals(order.getDeliveryChannel())) {
            throw new BizException("平台运力订单由平台骑手自动履约，无需商家发货");
        }
        if (!"PAID".equals(order.getStatus())) {
            throw new BizException("仅已支付订单可发货");
        }
        // 退款在审时不得继续履约：否则审核通过时会退掉一笔已发出的货
        if ("APPLIED".equals(order.getRefundStatus()) || "APPROVED".equals(order.getRefundStatus())) {
            throw new BizException("退款申请正在审核中，请先处理退款再发货");
        }
        // 部分退款后剩余件数仍可发货，但可发数量不得超过未退款件数：
        // 件数已被退完（含多次部分退款累计退完）时必须拦截，否则「钱退了、货照发」形成资损。
        if (remainingShippableQty(order.getId()) <= 0) {
            throw new BizException("订单商品已全部退款，无剩余商品可发货");
        }
        // R-02：预售订单未到预计发货时间不得发货（产地预售「到期统一发货」规则），
        // 避免商家在预售结束前提前发货，破坏「统一发货」业务语义。
        if ("PRESALE".equals(order.getOrderType())
                && order.getExpectedDeliveryTime() != null
                && LocalDateTime.now().isBefore(order.getExpectedDeliveryTime())) {
            throw new BizException("该预售商品尚未到发货时间，预计 "
                    + order.getExpectedDeliveryTime().format(
                        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                    + " 统一发货，请耐心等待");
        }
        // 冷链超温拦截（论文 4.3）：出库前校验冷链商品温度合规，超标禁止发货。
        // 产地直发不经本地门店冷链，温度校验由供应商在产地仓完成，不套用本地探针。
        boolean dropship = "DROPSHIP".equals(order.getFulfillmentMode());
        if (!dropship) {
            assertColdChain(order.getId());
        }
        boolean coldChain = "COLD_CHAIN".equals(order.getDeliveryType());
        LocalDateTime shipAt = LocalDateTime.now();
        // 冷链订单发货即生成运单号，后续温度采样/承运上报按运单绑定追溯
        LambdaUpdateWrapper<Order> shipUpdate = new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, "PAID")
                .set(Order::getStatus, "SHIPPED")
                .set(Order::getShipTime, shipAt);
        if (coldChain) {
            shipUpdate.set(Order::getWaybillNo, waybillOf(order));
        }
        // 历史直发单可能没有预计送达时间，发货时补一个 1-3 天的承诺，避免详情页空白
        if (dropship && order.getExpectedArrivalTime() == null) {
            shipUpdate.set(Order::getExpectedArrivalTime, shipAt.plusDays(2));
        }
        // CAS：仅 PAID → SHIPPED 成功才生效，防重复发货写入重复轨迹
        int rows = orderMapper.update(null, shipUpdate);
        if (rows == 0) {
            throw new BizException("订单状态已变更，请刷新后重试");
        }

        if (dropship) {
            // 产地直发是另一条履约链路：供应商现采现发 + 干线运输，不能复用门店拣货/同城配送节点
            addTrace(order.getId(), "产地直发", "供应商已接单，产地仓按单现采现发",
                    "产地仓", null);
            addTrace(order.getId(), "供应商已发货", "商品已从产地仓出库，交由干线物流承运",
                    "产地仓", null);
            addTrace(order.getId(), "干线运输中", "干线运输中，预计 1-3 天送达",
                    "产地干线", null);
            notificationService.create(order.getUserId(), "ORDER", "商品已发货",
                    "订单 " + order.getOrderNo() + " 已从产地仓发出（供应商直发），预计 1-3 天送达，可在订单详情查看物流轨迹。",
                    "SHIPPED:" + order.getOrderNo(), "/order/" + order.getOrderNo());
            return;
        }

        // 轨迹连续性：商家可能跳过「开始拣货/完成打包」直接发货，补齐前置节点，
        // 否则用户看到的轨迹会从「已发货」突然开始，无法解释商品何时拣货打包。
        Set<String> nodes = existingNodes(order.getId());
        if (!nodes.contains("拣货中")) {
            addTrace(order.getId(), "拣货中", "商家已接单，门店仓正在拣货打包",
                    "门店仓", coldChain ? new BigDecimal("4.0") : null, shipAt.minusMinutes(2));
        }
        if (!nodes.contains("已打包")) {
            addTrace(order.getId(), "已打包", "商品已拣货打包完成，等待配送员取货",
                    "门店仓", coldChain ? new BigDecimal("4.5") : null, shipAt.minusMinutes(1));
        }
        addTrace(order.getId(), "已发货", "商品已打包发出，正在前往分拨中心",
                "成都双流保税仓", coldChain ? new BigDecimal("4.0") : null, shipAt);
        addTrace(order.getId(), "运输中", "冷链专车运输中，全程温控",
                coldChain ? "成都冷链分拨中心" : "成都分拨中心",
                coldChain ? new BigDecimal("2.5") : null, shipAt.plusSeconds(5));

        // P2-3：发货结果主动触达（bizNo 以订单号幂等，重复发货已被 CAS 拦截，此处双保险）
        notificationService.create(order.getUserId(), "ORDER", "商品已发货",
                "订单 " + order.getOrderNo() + " 已由商家发出，可在订单详情查看物流轨迹。",
                "SHIPPED:" + order.getOrderNo(), "/order/" + order.getOrderNo());
    }

    @Override
    public void autoPickup(Long orderId) {
        Order order = orderMapper.selectById(orderId);
        if (order == null || !"PAID".equals(order.getStatus())) {
            return; // 幂等：仅已支付订单自动拣货
        }
        // 自动发货同样受「剩余可发件数」约束：部分退款已把件数退完时不能再整单发出
        if (remainingShippableQty(orderId) <= 0) {
            return;
        }
        // 冷链超温拦截（论文 4.3）：自动拣货亦需通过温控校验，脱冷则保持待拣货
        try {
            assertColdChain(order.getId());
        } catch (BizException e) {
            org.slf4j.LoggerFactory.getLogger(LogisticsServiceImpl.class)
                    .warn("自动拣货被冷链超温拦截，订单 {} 保持待处理：{}", orderId, e.getMessage());
            return;
        }
        // CAS：仅 PAID → SHIPPED 成功才写入轨迹，防支付回调重入导致重复拣货
        boolean coldChain = "COLD_CHAIN".equals(order.getDeliveryType());
        LambdaUpdateWrapper<Order> shipUpdate = new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, orderId)
                .eq(Order::getStatus, "PAID")
                .set(Order::getStatus, "SHIPPED")
                .set(Order::getShipTime, LocalDateTime.now());
        if (coldChain) {
            shipUpdate.set(Order::getWaybillNo, waybillOf(order));
        }
        int rows = orderMapper.update(null, shipUpdate);
        if (rows == 0) {
            return;
        }
        addTrace(order.getId(), "拣货中", "商家已接单，门店仓正在拣货打包",
                "门店仓", coldChain ? new BigDecimal("4.0") : null);
        addTrace(order.getId(), "已打包", "商品已拣货打包完成，等待配送员取货",
                "门店仓", coldChain ? new BigDecimal("4.5") : null);
        // 自动拣货直接进入 SHIPPED，必须补「已发货」节点，否则轨迹从拣货中跳到配送中
        addTrace(order.getId(), "已发货", "商品已打包发出，骑手正在前往取货",
                "门店仓", coldChain ? new BigDecimal("4.0") : null);
    }

    @Override
    public void startPicking(String orderNo, Long operatorUserId, String operatorRole) {
        if (!"MERCHANT".equals(operatorRole) && !"ADMIN".equals(operatorRole)) {
            throw new BizException("仅商家或平台管理员可执行拣货操作");
        }
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        assertOwnership(order, operatorUserId, operatorRole);
        if (!"PAID".equals(order.getStatus())) {
            throw new BizException("仅已支付订单可开始拣货");
        }
        if ("APPLIED".equals(order.getRefundStatus()) || "APPROVED".equals(order.getRefundStatus())) {
            throw new BizException("退款申请正在审核中，请先处理退款再拣货");
        }
        // 冷链超温拦截（论文 4.3）：拣货即前置校验，脱冷商品不进入发货环节
        assertColdChain(order.getId());
        if (existingNodes(order.getId()).contains("拣货中")) {
            throw new BizException("该订单已在拣货中");
        }
        boolean coldChain = "COLD_CHAIN".equals(order.getDeliveryType());
        addTrace(order.getId(), "拣货中", "商家已接单，门店仓正在拣货打包",
                "门店仓", coldChain ? new BigDecimal("4.0") : null);
    }

    @Override
    public void pickingDone(String orderNo, Long operatorUserId, String operatorRole) {
        if (!"MERCHANT".equals(operatorRole) && !"ADMIN".equals(operatorRole)) {
            throw new BizException("仅商家或平台管理员可执行拣货操作");
        }
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        assertOwnership(order, operatorUserId, operatorRole);
        if (!"PAID".equals(order.getStatus())) {
            throw new BizException("仅已支付订单可执行拣货完成");
        }
        if ("APPLIED".equals(order.getRefundStatus()) || "APPROVED".equals(order.getRefundStatus())) {
            throw new BizException("退款申请正在审核中，请先处理退款再打包");
        }
        Set<String> nodes = existingNodes(order.getId());
        if (!nodes.contains("拣货中")) {
            throw new BizException("请先开始拣货");
        }
        if (nodes.contains("已打包")) {
            throw new BizException("该订单已打包完成");
        }
        boolean coldChain = "COLD_CHAIN".equals(order.getDeliveryType());
        addTrace(order.getId(), "已打包", "商品已拣货打包完成，等待配送员取货",
                "门店仓", coldChain ? new BigDecimal("4.5") : null);
    }

    @Override
    public void simulateNext(String orderNo, Long operatorUserId, String operatorRole) {
        if (!"MERCHANT".equals(operatorRole) && !"ADMIN".equals(operatorRole) && !"RIDER".equals(operatorRole)) {
            throw new BizException("仅商家、平台管理员或承配骑手可执行模拟配送");
        }
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        assertOwnership(order, operatorUserId, operatorRole);
        // 平台运力订单由平台定时任务自动推进（取货/送达全自动），商家手动推进会与平台流转冲突
        if ("PLATFORM".equals(order.getDeliveryChannel())) {
            throw new BizException("平台运力订单由平台自动推进配送，无需手动操作");
        }
        if (!"SHIPPED".equals(order.getStatus())) {
            throw new BizException("仅配送中的订单可推进");
        }
        boolean coldChain = "COLD_CHAIN".equals(order.getDeliveryType());
        boolean halfHour = "HALF_HOUR".equals(order.getDeliveryMode());
        boolean dropship = "DROPSHIP".equals(order.getFulfillmentMode());
        Set<String> nodes = existingNodes(order.getId());
        LocalDateTime now = LocalDateTime.now();

        // 产地直发：干线运输 + 目的地同城派送，节点与本地即时配送不同，不能混用
        if (dropship) {
            if (!nodes.contains("产地直发")) {
                addTrace(order.getId(), "产地直发", "供应商已接单，产地仓按单现采现发",
                        "产地仓", null, now);
                return;
            }
            if (!nodes.contains("供应商已发货")) {
                addTrace(order.getId(), "供应商已发货", "商品已从产地仓出库，交由干线物流承运",
                        "产地仓", null, now);
                return;
            }
            if (!nodes.contains("干线运输中")) {
                addTrace(order.getId(), "干线运输中", "干线运输中，预计 1-3 天送达",
                        "产地干线", null, now);
                return;
            }
            if (!nodes.contains("已到达目的地城市")) {
                addTrace(order.getId(), "已到达目的地城市", "干线已到达目的地城市，正在转同城配送",
                        "目的地城市", null, now);
                return;
            }
            if (!nodes.contains("派送中")) {
                addTrace(order.getId(), "派送中", "配送员正在送货途中，请保持电话畅通",
                        "目的地附近", null, now);
                return;
            }
            if (!nodes.contains("已签收")) {
                // CAS 先置态再落轨迹：并发/重复点击失败时不留下一条「签收但仍配送中」的孤轨迹
                int flipped = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                        .eq(Order::getId, order.getId())
                        .eq(Order::getStatus, "SHIPPED")
                        .set(Order::getStatus, "DELIVERED")
                        .set(Order::getReceiveTime, now));
                if (flipped == 0) {
                    return;
                }
                addTrace(order.getId(), "已签收", "快件已签收，感谢您的信任。生鲜商品请尽快冷藏保存",
                        "收货地址", null, now);
                return;
            }
            throw new BizException("该订单配送流程已走完");
        }

        if (halfHour) {
            if (!nodes.contains("配送中")) {
                addTrace(order.getId(), "配送中", "骑手已取货，正在飞速配送，请保持电话畅通",
                        "门店仓", coldChain ? new BigDecimal("4.0") : null, now);
                return;
            }
            if (!nodes.contains("已送达")) {
                // CAS 先置态再落轨迹，避免 CAS 失败仍写入终态轨迹导致状态卡在配送中
                int flipped = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                        .eq(Order::getId, order.getId())
                        .eq(Order::getStatus, "SHIPPED")
                        .set(Order::getStatus, "DELIVERED")
                        .set(Order::getReceiveTime, now));
                if (flipped == 0) {
                    return;
                }
                addTrace(order.getId(), "已送达", "订单已送达，请查收。生鲜商品请尽快冷藏保存",
                        "收货地址", coldChain ? new BigDecimal("4.5") : null, now);
                return;
            }
        } else {
            if (!nodes.contains("已到达配送站")) {
                addTrace(order.getId(), "已到达配送站", "快件已到达目的地配送站，即将派送",
                        "配送站", coldChain ? new BigDecimal("3.5") : null, now);
                return;
            }
            if (!nodes.contains("派送中")) {
                addTrace(order.getId(), "派送中", "配送员正在送货途中，请保持电话畅通",
                        "目的地附近", coldChain ? new BigDecimal("4.5") : null, now);
                return;
            }
            if (!nodes.contains("已签收")) {
                // CAS 先置态再落轨迹，避免 CAS 失败仍写入终态轨迹导致状态卡在配送中
                int flipped = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                        .eq(Order::getId, order.getId())
                        .eq(Order::getStatus, "SHIPPED")
                        .set(Order::getStatus, "DELIVERED")
                        .set(Order::getReceiveTime, now));
                if (flipped == 0) {
                    return;
                }
                addTrace(order.getId(), "已签收", "快件已签收，感谢您的信任。生鲜商品请尽快冷藏保存",
                        "收货地址", coldChain ? new BigDecimal("5.0") : null, now);
                return;
            }
        }
        throw new BizException("该订单配送流程已走完");
    }

    /**
     * 运输进度模拟（演示用）：每 60s 推进已发货订单的轨迹节点。
     * 标准配送：发货后 3 分钟到达配送站；6 分钟派送中；9 分钟已签收。
     * 半小时达：发货（拣货）后 20 秒配送中；45 秒已送达。
     */
    @Scheduled(fixedDelayString = "${logistics.progress-interval-ms:60000}")
    @ScheduledLocked(key = "logistics-progress", ttlSeconds = 55)
    public void autoProgress() {
        List<Order> shipping = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getStatus, "SHIPPED")
                .isNotNull(Order::getShipTime));
        LocalDateTime now = LocalDateTime.now();
        for (Order order : shipping) {
            // 剧本化演示单（FDEMO 前缀）交给 DemoDataInitializer 钉时间窗：本任务按 shipTime+9 分钟
            // 就会把它推到「已签收」，而种子的冷链在途轨迹与 SLA 超时告警都依赖它停在这一步。
            if (order.getOrderNo() != null && order.getOrderNo().startsWith("FDEMO")) {
                continue;
            }
            LocalDateTime shipTime = order.getShipTime();
            boolean coldChain = "COLD_CHAIN".equals(order.getDeliveryType());
            boolean halfHour = "HALF_HOUR".equals(order.getDeliveryMode());
            boolean dropship = "DROPSHIP".equals(order.getFulfillmentMode());
            Set<String> nodes = existingNodes(order.getId());
            String terminalNode = halfHour ? "已送达" : "已签收";

            // 自愈：并发写曾出现「终态轨迹已写、订单仍 SHIPPED」的卡单，按最后一条轨迹时间补齐状态
            if (nodes.contains(terminalNode)) {
                LocalDateTime last = lastTraceTime(order.getId());
                orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                        .eq(Order::getId, order.getId())
                        .eq(Order::getStatus, "SHIPPED")
                        .set(Order::getStatus, "DELIVERED")
                        .set(Order::getReceiveTime, last == null ? now : last));
                continue;
            }

            if (dropship) {
                // 产地直发按「干支线 + 目的地同城派送」推进，与本地 3/6/9 分钟节奏区分
                LocalDateTime arriveCityAt = shipTime.plusHours(6);
                LocalDateTime deliveringAt = shipTime.plusHours(30);
                LocalDateTime deliveredAt = shipTime.plusHours(47);
                if (!nodes.contains("已到达目的地城市") && arriveCityAt.isBefore(now)) {
                    addTrace(order.getId(), "已到达目的地城市", "干线已到达目的地城市，正在转同城配送",
                            "目的地城市", null, arriveCityAt);
                }
                if (!nodes.contains("派送中") && deliveringAt.isBefore(now)) {
                    addTrace(order.getId(), "派送中", "配送员正在送货途中，请保持电话畅通",
                            "目的地附近", null, deliveringAt);
                }
                if (!nodes.contains("已签收") && deliveredAt.isBefore(now)) {
                    completeWithTrace(order, "已签收", "快件已签收，感谢您的信任。生鲜商品请尽快冷藏保存",
                            "收货地址", null, deliveredAt);
                }
                continue;
            }

            if (halfHour) {
                // 半小时达专属节奏（模拟骑手飞速配送）
                LocalDateTime deliveringAt = shipTime.plusSeconds(20);
                LocalDateTime deliveredAt = shipTime.plusSeconds(45);
                if (!nodes.contains("配送中") && deliveringAt.isBefore(now)) {
                    addTrace(order.getId(), "配送中", "骑手已取货，正在飞速配送，请保持电话畅通",
                            "门店仓", coldChain ? new BigDecimal("4.0") : null, deliveringAt);
                }
                if (!nodes.contains("已送达") && deliveredAt.isBefore(now)) {
                    completeWithTrace(order, "已送达", "订单已送达，请查收。生鲜商品请尽快冷藏保存",
                            "收货地址", coldChain ? new BigDecimal("4.5") : null, deliveredAt);
                }
                continue;
            }

            LocalDateTime arrivedAt = shipTime.plusMinutes(3);
            LocalDateTime deliveringAt = shipTime.plusMinutes(6);
            LocalDateTime deliveredAt = shipTime.plusMinutes(9);
            if (!nodes.contains("已到达配送站") && arrivedAt.isBefore(now)) {
                addTrace(order.getId(), "已到达配送站", "快件已到达目的地配送站，即将派送",
                        "配送站", coldChain ? new BigDecimal("3.5") : null, arrivedAt);
            }
            if (!nodes.contains("派送中") && deliveringAt.isBefore(now)) {
                addTrace(order.getId(), "派送中", "配送员正在送货途中，请保持电话畅通",
                        "目的地附近", coldChain ? new BigDecimal("4.5") : null, deliveringAt);
            }
            if (!nodes.contains("已签收") && deliveredAt.isBefore(now)) {
                completeWithTrace(order, "已签收", "快件已签收，感谢您的信任。生鲜商品请尽快冷藏保存",
                        "收货地址", coldChain ? new BigDecimal("5.0") : null, deliveredAt);
            }
        }
    }

    /**
     * 终态推进：CAS 先置 DELIVERED 并写收货时间，成功后才落终态轨迹；
     * 若并发/手动推进已把轨迹时间推后，回写为实际落库时间，保证「收货时间 ≤ 签收轨迹」一致。
     */
    private boolean completeWithTrace(Order order, String node, String description, String location,
                                      BigDecimal coldTemp, LocalDateTime traceTime) {
        int flipped = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, "SHIPPED")
                .set(Order::getStatus, "DELIVERED")
                .set(Order::getReceiveTime, traceTime));
        if (flipped == 0) {
            return false;
        }
        LocalDateTime at = addTrace(order.getId(), node, description, location, coldTemp, traceTime);
        if (at != null && !at.equals(traceTime)) {
            orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .set(Order::getReceiveTime, at));
        }
        return true;
    }

    private Set<String> existingNodes(Long orderId) {
        return traceMapper.selectList(new LambdaQueryWrapper<LogisticsTrace>()
                        .eq(LogisticsTrace::getOrderId, orderId))
                .stream().map(LogisticsTrace::getNode).collect(Collectors.toSet());
    }

    /**
     * 剩余可发件数 = Σ各订单行（下单件数 − 已退款件数）。
     * 只统计 status=REFUNDED 的退款明细：审核中的退款尚未执行，不能提前阻断发货；
     * 全额退款整单已置 CANCELLED，不进入发货流程。
     */
    private int remainingShippableQty(Long orderId) {
        List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId));
        if (items.isEmpty()) {
            return 0;
        }
        List<OrderRefund> refunds = orderRefundMapper.selectList(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getOrderId, orderId)
                .eq(OrderRefund::getStatus, "REFUNDED"));
        Map<Long, Integer> refundedByItem = new HashMap<>();
        if (!refunds.isEmpty()) {
            List<Long> refundIds = refunds.stream().map(OrderRefund::getId).toList();
            for (OrderRefundItem ri : orderRefundItemMapper.selectList(
                    new LambdaQueryWrapper<OrderRefundItem>().in(OrderRefundItem::getRefundId, refundIds))) {
                if (ri.getOrderItemId() == null) {
                    continue;
                }
                refundedByItem.merge(ri.getOrderItemId(),
                        ri.getQuantity() == null ? 0 : ri.getQuantity(), Integer::sum);
            }
        }
        int remain = 0;
        for (OrderItem item : items) {
            int qty = item.getQuantity() == null ? 0 : item.getQuantity();
            remain += Math.max(0, qty - refundedByItem.getOrDefault(item.getId(), 0));
        }
        return remain;
    }

    /** 冷链运单号：已生成则复用，否则按订单号派生（幂等，重试不换单） */
    private String waybillOf(Order order) {
        if (order.getWaybillNo() != null && !order.getWaybillNo().isBlank()) {
            return order.getWaybillNo();
        }
        return "CC" + order.getOrderNo();
    }

    /** 冷链超温拦截（论文 4.3）：校验订单内冷链商品温度是否合规，超标由 ColdChainService 抛错。 */
    private void assertColdChain(Long orderId) {
        List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId));
        List<Long> productIds = items.stream().map(OrderItem::getProductId).toList();
        if (!productIds.isEmpty()) {
            coldChainService.assertShippable(orderId, productIds);
        }
    }

    private LocalDateTime addTrace(Long orderId, String node, String description, String location, BigDecimal coldTemp) {
        return addTrace(orderId, node, description, location, coldTemp, LocalDateTime.now());
    }

    /**
     * 写入轨迹并保证同订单时间单调：自动推进/手动推进并发时，后写入的节点不会早于前一个节点，
     * 避免前端出现「已签收」排在「派送中」之前的时间倒挂。返回实际落库时间。
     */
    private LocalDateTime addTrace(Long orderId, String node, String description, String location,
                                   BigDecimal coldTemp, LocalDateTime traceTime) {
        LocalDateTime last = lastTraceTime(orderId);
        LocalDateTime at = traceTime == null ? LocalDateTime.now() : traceTime;
        if (last != null && !at.isAfter(last)) {
            at = last.plusSeconds(1);
        }
        LogisticsTrace trace = new LogisticsTrace();
        trace.setOrderId(orderId);
        trace.setNode(node);
        trace.setDescription(description);
        trace.setLocation(location);
        trace.setColdTemp(coldTemp);
        trace.setTraceTime(at);
        traceMapper.insert(trace);
        return at;
    }

    private LocalDateTime lastTraceTime(Long orderId) {
        LogisticsTrace last = traceMapper.selectOne(new LambdaQueryWrapper<LogisticsTrace>()
                .eq(LogisticsTrace::getOrderId, orderId)
                .orderByDesc(LogisticsTrace::getTraceTime)
                .orderByDesc(LogisticsTrace::getId)
                .last("limit 1"));
        return last == null ? null : last.getTraceTime();
    }

    private LogisticsTraceVO toVO(LogisticsTrace t) {
        LogisticsTraceVO vo = new LogisticsTraceVO();
        vo.setId(t.getId());
        vo.setNode(t.getNode());
        vo.setDescription(t.getDescription());
        vo.setLocation(t.getLocation());
        vo.setColdTemp(t.getColdTemp());
        vo.setTraceTime(t.getTraceTime());
        return vo;
    }
}
