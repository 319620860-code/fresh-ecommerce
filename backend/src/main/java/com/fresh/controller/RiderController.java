package com.fresh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.algorithm.RiderCapacity;
import com.fresh.common.BizException;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.entity.LogisticsTrace;
import com.fresh.entity.Order;
import com.fresh.entity.Rider;
import com.fresh.mapper.LogisticsTraceMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.RiderMapper;
import com.fresh.service.DeliveryCapacityRiskService;
import com.fresh.service.LogisticsService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 骑手端（对标竞品形态：骑手作业是独立端，不塞进消费者 App）。
 *
 * <p>动作与状态机一一对应，且全部以「订单挂在我名下」为归属前提：
 * 接单=留痕（不推进状态）、取货=发货、送达=配送推进到已送达。
 * 位置上报刷新骑手坐标，直接参与下一次派单的就近与半径判定。</p>
 *
 * <p>账号由演示数据播种（用户名 rider01…、role=RIDER），登录复用 {@code POST /api/auth/login}。</p>
 */
@RestController
@RequestMapping("/api/rider")
@RequireRole(value = {"RIDER"}, message = "仅骑手账号可访问骑手端")
public class RiderController {

    private static final Logger log = LoggerFactory.getLogger(RiderController.class);

    @Autowired
    private RiderMapper riderMapper;
    @Autowired
    private DeliveryCapacityRiskService deliveryCapacityRiskService;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private LogisticsTraceMapper logisticsTraceMapper;
    @Autowired
    private LogisticsService logisticsService;

    /** 我的资料：状态、并单容量、在途单量、服务半径 */
    @GetMapping("/profile")
    public Result<Map<String, Object>> profile() {
        Rider rider = currentRider();
        List<Order> mine = occupyingOrders(rider.getId());
        int maxLoad = RiderCapacity.normalizeMaxLoad(rider.getMaxLoad());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", rider.getId());
        out.put("name", rider.getName());
        out.put("phone", rider.getPhone());
        out.put("status", rider.getStatus());
        out.put("maxLoad", maxLoad);
        out.put("activeOrders", mine.size());
        out.put("headroom", Math.max(0, maxLoad - mine.size()));
        out.put("serviceRadiusKm", RiderCapacity.normalizeRadiusKm(rider.getServiceRadiusKm()));
        out.put("latitude", rider.getLatitude());
        out.put("longitude", rider.getLongitude());
        return Result.success(out);
    }

    /** 上线 / 下线：只接受 IDLE 与 OFFLINE，满载位由派单与释放维护 */
    @PostMapping("/status")
    public Result<Map<String, Object>> updateStatus(@RequestBody @Valid StatusForm form) {
        Rider rider = currentRider();
        String want = form.getStatus();
        if (!RiderCapacity.IDLE.equals(want) && !RiderCapacity.OFFLINE.equals(want)) {
            throw new BizException("状态只能是 IDLE（上线接单）或 OFFLINE（下线）");
        }
        if (RiderCapacity.OFFLINE.equals(want) && !occupyingOrders(rider.getId()).isEmpty()) {
            throw new BizException("名下仍有 " + occupyingOrders(rider.getId()).size()
                    + " 单待履约，请先完成配送再下线");
        }
        riderMapper.update(null, new LambdaUpdateWrapper<Rider>()
                .eq(Rider::getId, rider.getId())
                .set(Rider::getStatus, want));
        // 上下线是运力实质性变化：复核本店已承诺半小时达的在途单，只打风险标记，
        // 不撤销承诺、不改配送模式；标记失败也不能影响骑手状态操作本身
        refreshCapacityRisk(rider.getMerchantId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", want);
        out.put("message", RiderCapacity.IDLE.equals(want) ? "已上线，开始接单" : "已下线，不再参与派单");
        return Result.success(out);
    }

    /**
     * 我的配送任务：待取货（PAID）/ 配送中（SHIPPED）/ 待用户确认（DELIVERED）。
     * 未支付订单不下发给骑手，手机号在支付前脱敏展示。
     */
    @GetMapping("/orders")
    public Result<Map<String, Object>> orders() {
        Rider rider = currentRider();
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        grouped.put("todo", new ArrayList<>());
        grouped.put("doing", new ArrayList<>());
        grouped.put("done", new ArrayList<>());
        List<Order> orders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getRiderId, rider.getId())
                .in(Order::getStatus, List.of("CREATED", "PAID", "SHIPPED", "DELIVERED"))
                .orderByAsc(Order::getId));
        // 「已接单」只存在于配送轨迹里，批量回查一次，避免每单一条 SQL
        Set<Long> acceptedIds = orders.isEmpty() ? Set.of() : logisticsTraceMapper.selectList(
                new LambdaQueryWrapper<LogisticsTrace>()
                        .in(LogisticsTrace::getOrderId, orders.stream().map(Order::getId).toList())
                        .eq(LogisticsTrace::getNode, "骑手已接单"))
                .stream().map(LogisticsTrace::getOrderId).collect(Collectors.toSet());
        for (Order o : orders) {
            Map<String, Object> row = taskVO(o);
            row.put("accepted", acceptedIds.contains(o.getId()));
            switch (o.getStatus()) {
                case "PAID" -> grouped.get("todo").add(row);
                case "SHIPPED" -> grouped.get("doing").add(row);
                case "DELIVERED" -> grouped.get("done").add(row);
                default -> { /* CREATED 未支付：不下发 */ }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.putAll(grouped);
        out.put("total", grouped.values().stream().mapToInt(List::size).sum());
        return Result.success(out);
    }

    /** 接单（只留痕，不推进状态机） */
    @PostMapping("/orders/{orderNo}/accept")
    public Result<Void> accept(@PathVariable String orderNo) {
        logisticsService.riderAccept(orderNo, UserContext.getUserId());
        return Result.success(null);
    }

    /** 取货 = 发货（PAID → SHIPPED，沿用同一套状态机与冷链运单规则） */
    @PostMapping("/orders/{orderNo}/pickup")
    public Result<Void> pickup(@PathVariable String orderNo) {
        logisticsService.ship(orderNo, UserContext.getUserId(), "RIDER");
        return Result.success(null);
    }

    /** 送达 = 把配送状态推进到 DELIVERED（中途节点按同一状态机逐格推进） */
    @PostMapping("/orders/{orderNo}/deliver")
    public Result<Void> deliver(@PathVariable String orderNo) {
        Long userId = UserContext.getUserId();
        for (int i = 0; i < 6; i++) {
            Order order = orderOf(orderNo, userId);
            if ("DELIVERED".equals(order.getStatus()) || "COMPLETED".equals(order.getStatus())) {
                return Result.success(null);
            }
            logisticsService.simulateNext(orderNo, userId, "RIDER");
        }
        throw new BizException("配送状态推进异常，请联系平台管理员核查订单 " + orderNo);
    }

    /** 位置上报：刷新骑手坐标，参与下一次派单的就近与服务半径判定 */
    @PostMapping("/location")
    public Result<Map<String, Object>> location(@RequestBody @Valid LocationForm form) {
        Rider rider = currentRider();
        riderMapper.update(null, new LambdaUpdateWrapper<Rider>()
                .eq(Rider::getId, rider.getId())
                .set(Rider::getLatitude, form.getLatitude())
                .set(Rider::getLongitude, form.getLongitude()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("latitude", form.getLatitude());
        out.put("longitude", form.getLongitude());
        out.put("message", "位置已上报");
        return Result.success(out);
    }

    // ---------- 内部 ----------

    /** 运力变化后复核本店半小时达在途单的风险标记；失败只告警，不影响主操作 */
    private void refreshCapacityRisk(Long merchantId) {
        try {
            deliveryCapacityRiskService.refreshMerchant(merchantId);
        } catch (Exception e) {
            log.warn("运力风险复核失败 merchantId={}: {}", merchantId, e.getMessage());
        }
    }

    private Rider currentRider() {
        Rider rider = riderMapper.selectOne(new LambdaQueryWrapper<Rider>()
                .eq(Rider::getUserId, UserContext.getUserId()).last("limit 1"));
        if (rider == null) {
            throw new BizException("当前账号未关联骑手运力记录，请联系平台管理员开通");
        }
        return rider;
    }

    private List<Order> occupyingOrders(Long riderId) {
        return orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getRiderId, riderId)
                .in(Order::getStatus, RiderCapacity.OCCUPYING_STATUSES)
                .orderByAsc(Order::getId));
    }

    private Order orderOf(String orderNo, Long userId) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        Rider rider = currentRider();
        if (!rider.getId().equals(order.getRiderId())) {
            throw new BizException("该订单不在你的配送任务中");
        }
        return order;
    }

    private Map<String, Object> taskVO(Order o) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("orderNo", o.getOrderNo());
        row.put("status", o.getStatus());
        row.put("payAmount", o.getPayAmount());
        row.put("deliveryMode", o.getDeliveryMode());
        row.put("deliveryType", o.getDeliveryType());
        row.put("receiverName", o.getReceiverName());
        row.put("receiverPhone", maskPhone(o.getReceiverPhone(), "CREATED".equals(o.getStatus())));
        row.put("receiverAddress", o.getReceiverAddress());
        row.put("expectedArrivalTime", o.getExpectedArrivalTime());
        row.put("etaMinutes", o.getEtaMinutes());
        row.put("deliveryDistanceKm", o.getDeliveryDistanceKm());
        row.put("createdAt", o.getCreatedAt());
        return row;
    }

    /** 未支付订单不下发真实号码（骑手无需知道，且列表可被误分享） */
    private static String maskPhone(String phone, boolean masked) {
        if (phone == null || !masked) {
            return phone;
        }
        return phone.length() >= 7 ? phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4) : "****";
    }

    @Data
    public static class StatusForm {
        @NotNull(message = "请选择状态")
        private String status;
    }

    @Data
    public static class LocationForm {
        @NotNull(message = "请填写纬度")
        @jakarta.validation.constraints.DecimalMin(value = "-90", message = "纬度必须在 -90~90 之间")
        @jakarta.validation.constraints.DecimalMax(value = "90", message = "纬度必须在 -90~90 之间")
        private BigDecimal latitude;
        @NotNull(message = "请填写经度")
        @jakarta.validation.constraints.DecimalMin(value = "-180", message = "经度必须在 -180~180 之间")
        @jakarta.validation.constraints.DecimalMax(value = "180", message = "经度必须在 -180~180 之间")
        private BigDecimal longitude;
    }
}
