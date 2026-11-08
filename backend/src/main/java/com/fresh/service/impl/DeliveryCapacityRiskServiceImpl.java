package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.algorithm.RiderCapacity;
import com.fresh.common.BizException;
import com.fresh.common.DeliveryMode;
import com.fresh.common.DeliveryReasonCode;
import com.fresh.common.OrderStatusText;
import com.fresh.common.PrivacyMask;
import com.fresh.dto.CapacityRiskOrderVO;
import com.fresh.dto.CapacityRiderVO;
import com.fresh.entity.Address;
import com.fresh.entity.LogisticsTrace;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.Rider;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.LogisticsTraceMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.RiderMapper;
import com.fresh.service.DeliveryCapacityRiskService;
import com.fresh.service.DeliveryEligibilityService;
import com.fresh.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 运力风险标记与运营处置实现。
 *
 * <p>风险标记只写 {@code capacity_risk / capacity_risk_reason / capacity_risk_at}，
 * 刻意不碰 {@code delivery_mode / expected_arrival_time / status / rider_id}：
 * 已给出的 30 分钟承诺既不撤销也不改写，只让后台看见「承诺还在，但运力没了」。</p>
 *
 * <p>运营处置（补派骑手 / 联系商家 / 标记处理）只追加
 * {@code capacity_risk_handled_*} 留痕并把订单移出清单；手动复核会先清留痕，
 * 再按最新运力事实重新判定（与 Mock 的 refresh 同口径）。</p>
 */
@Service
public class DeliveryCapacityRiskServiceImpl implements DeliveryCapacityRiskService {

    private static final Logger log = LoggerFactory.getLogger(DeliveryCapacityRiskServiceImpl.class);

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter BUSINESS_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");

    /** 仍需要运力履约、且已给出承诺的订单状态 */
    private static final List<String> ACTIVE_STATUSES = List.of("PAID", "SHIPPED");

    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private AddressMapper addressMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private RiderMapper riderMapper;
    @Autowired
    private LogisticsTraceMapper logisticsTraceMapper;
    @Autowired
    private DeliveryEligibilityService deliveryEligibilityService;
    @Autowired
    private NotificationService notificationService;

    @Override
    public int refreshMerchant(Long merchantId) {
        if (merchantId == null) {
            return 0;
        }
        List<Order> orders = scopeOrders(merchantId);
        return reconcile(orders, false)[0];
    }

    @Override
    public int refreshAll() {
        List<Order> orders = scopeOrders(null);
        return reconcile(orders, false)[0];
    }

    @Override
    @Transactional
    public RefreshOutcome refresh(Long merchantId) {
        List<Order> orders = scopeOrders(merchantId);
        int[] stat = reconcile(orders, true);
        return new RefreshOutcome(stat[0], stat[1], nowSec());
    }

    @Override
    public Page<CapacityRiskOrderVO> pageRisks(Long merchantId, long page, long size) {
        long safePage = Math.max(1, page);
        long safeSize = Math.min(100, Math.max(1, size));
        Page<Order> raw = orderMapper.selectPage(new Page<>(safePage, safeSize),
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getCapacityRisk, 1)
                        .isNull(Order::getCapacityRiskHandledAt)
                        .eq(Order::getDeliveryMode, DeliveryMode.HALF_HOUR.code())
                        .in(Order::getStatus, ACTIVE_STATUSES)
                        .eq(merchantId != null, Order::getMerchantId, merchantId)
                        .orderByDesc(Order::getCapacityRiskAt)
                        .orderByDesc(Order::getId));

        Page<CapacityRiskOrderVO> result = new Page<>(raw.getCurrent(), raw.getSize(), raw.getTotal());
        List<Order> records = raw.getRecords();
        Map<Long, Merchant> merchants = merchantMap(records);
        Map<Long, List<Rider>> ridersByMerchant = ridersByMerchant(records);
        Map<Long, Long> loads = riderLoads(ridersByMerchant);

        List<CapacityRiskOrderVO> rows = new ArrayList<>(records.size());
        for (Order order : records) {
            Merchant merchant = order.getMerchantId() == null ? null : merchants.get(order.getMerchantId());
            List<Rider> riders = order.getMerchantId() == null ? List.of()
                    : ridersByMerchant.getOrDefault(order.getMerchantId(), List.of());

            CapacityRiskOrderVO vo = new CapacityRiskOrderVO();
            vo.setId(order.getId());
            vo.setOrderId(order.getId());
            vo.setOrderNo(order.getOrderNo());
            vo.setMerchantId(order.getMerchantId());
            vo.setMerchantName(merchant == null ? "" : nullToEmpty(merchant.getShopName()));
            vo.setMerchantContactName(merchant == null ? "" : nullToEmpty(merchant.getContactName()));
            vo.setMerchantContactPhone(merchant == null ? "" : nullToEmpty(merchant.getContactPhone()));
            vo.setStatus(order.getStatus());
            vo.setStatusText(statusText(order.getStatus()));
            vo.setDeliveryMode(order.getDeliveryMode());
            vo.setDeliveryModeText(deliveryModeText(order.getDeliveryMode()));
            vo.setExpectedArrivalTime(order.getExpectedArrivalTime());
            vo.setPromiseUnchanged(true);
            vo.setRiderId(order.getRiderId());
            vo.setRiderName(order.getRiderName());
            Rider rider = order.getRiderId() == null ? null : findRider(riders, order.getRiderId());
            if (rider != null) {
                int maxLoad = RiderCapacity.normalizeMaxLoad(rider.getMaxLoad());
                vo.setRiderLoad(loads.getOrDefault(rider.getId(), 0L).intValue());
                vo.setRiderMaxLoad(maxLoad);
            }
            vo.setOnlineRiderCount((int) riders.stream().filter(this::online).count());
            vo.setFreeRiderCount((int) riders.stream()
                    .filter(r -> online(r) && RiderCapacity.hasHeadroom(
                            loads.getOrDefault(r.getId(), 0L), RiderCapacity.normalizeMaxLoad(r.getMaxLoad())))
                    .count());
            vo.setMerchantAuditStatus(merchant == null ? null : merchant.getAuditStatus());
            vo.setMerchantStatusText(merchant == null ? "门店不存在" : merchantStatusText(merchant.getAuditStatus()));
            vo.setMerchantBusinessHours(merchant == null ? "" : businessHours(merchant));
            vo.setCapacityRiskReason(order.getCapacityRiskReason());
            vo.setCapacityRiskReasonLabel(reasonLabel(order.getCapacityRiskReason()));
            vo.setCapacityRiskText("已承诺半小时达，当前无可派运力；请补派骑手或联系商家");
            vo.setCapacityRiskAt(order.getCapacityRiskAt());
            vo.setCapacityRiskContactedAt(order.getCapacityRiskContactedAt());
            vo.setCapacityRiskContactedAction(order.getCapacityRiskHandledAction());
            vo.setReceiverName(PrivacyMask.maskName(order.getReceiverName()));
            vo.setReceiverPhone(PrivacyMask.maskPhone(order.getReceiverPhone()));
            vo.setReceiverAddress(PrivacyMask.maskAddress(order.getReceiverAddress()));
            vo.setCreatedAt(order.getCreatedAt());
            rows.add(vo);
        }
        result.setRecords(rows);
        return result;
    }

    @Override
    public Map<String, Object> riders(Long merchantId) {
        if (merchantId == null) {
            throw new BizException("请先指定商家");
        }
        List<Rider> riders = riderMapper.selectList(new LambdaQueryWrapper<Rider>()
                .eq(Rider::getMerchantId, merchantId)
                .orderByAsc(Rider::getId));
        Map<Long, Long> loads = riderLoads(Map.of(merchantId, riders));
        List<CapacityRiderVO> records = new ArrayList<>(riders.size());
        int selectable = 0;
        for (Rider rider : riders) {
            int maxLoad = RiderCapacity.normalizeMaxLoad(rider.getMaxLoad());
            long load = loads.getOrDefault(rider.getId(), 0L);
            boolean online = online(rider);
            boolean full = !RiderCapacity.hasHeadroom(load, maxLoad);
            boolean canSelect = online && !full;
            if (canSelect) {
                selectable++;
            }
            CapacityRiderVO vo = new CapacityRiderVO();
            vo.setId(rider.getId());
            vo.setName(rider.getName());
            vo.setPhone(rider.getPhone());
            vo.setMaxLoad(maxLoad);
            vo.setLoad((int) load);
            vo.setOnline(online);
            vo.setFull(full);
            vo.setSelectable(canSelect);
            vo.setStatusText(!online ? "离线" : (full ? "满载" : "空闲"));
            records.add(vo);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("merchantId", merchantId);
        out.put("records", records);
        out.put("selectable", selectable);
        return out;
    }

    @Override
    @Transactional
    public Map<String, Object> assignRider(String orderNo, Long riderId, boolean force) {
        Order order = requireOrder(orderNo);
        if (!ACTIVE_STATUSES.contains(order.getStatus())) {
            throw new BizException("订单已结束，无法派单");
        }
        if (!isInRiskList(order)) {
            throw new BizException("该订单当前不在运力风险列表中");
        }
        Merchant merchant = order.getMerchantId() == null ? null : merchantMapper.selectById(order.getMerchantId());
        if (merchant == null) {
            throw new BizException("门店不存在，无法补派骑手");
        }
        if (!"APPROVED".equals(merchant.getAuditStatus())) {
            throw new BizException("门店当前不可调度（" + merchantStatusText(merchant.getAuditStatus())
                    + "），无法补派骑手；请先联系商家或等待门店恢复营业");
        }
        List<Rider> riders = riderMapper.selectList(new LambdaQueryWrapper<Rider>()
                .eq(Rider::getMerchantId, merchant.getId())
                .orderByAsc(Rider::getId));
        long onlineCount = riders.stream().filter(this::online).count();
        if (onlineCount == 0) {
            throw new BizException("本店没有在线骑手（在线 0 人），无法补派；请先联系商家安排骑手上线，或与用户协商改约");
        }
        boolean overdue = order.getExpectedArrivalTime() != null
                && LocalDateTime.now().isAfter(order.getExpectedArrivalTime());
        if (overdue && !force) {
            throw new BizException("该单承诺送达时间 " + order.getExpectedArrivalTime().format(TIME_FMT)
                    + " 已超时，补派骑手不会改变承诺时间；请先与用户协商，再决定是否继续配送");
        }
        if (riderId == null) {
            throw new BizException("请选择要补派的骑手");
        }
        Rider rider = riders.stream().filter(r -> riderId.equals(r.getId())).findFirst().orElse(null);
        if (rider == null) {
            throw new BizException("该骑手不属于本店（订单门店：" + nullToEmpty(merchant.getShopName()) + "），无法派单");
        }
        if (!online(rider)) {
            throw new BizException("骑手「" + nullToEmpty(rider.getName()) + "」当前离线，无法补派；请选择在线骑手");
        }
        Map<Long, Long> loads = riderLoads(Map.of(merchant.getId(), riders));
        long load = loads.getOrDefault(rider.getId(), 0L);
        int maxLoad = RiderCapacity.normalizeMaxLoad(rider.getMaxLoad());
        if (!RiderCapacity.hasHeadroom(load, maxLoad)) {
            throw new BizException("骑手「" + nullToEmpty(rider.getName()) + "」已满载（在手 "
                    + load + "/" + maxLoad + " 单），请选择其他骑手");
        }

        LocalDateTime now = nowSec();
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getRiderId, rider.getId())
                .set(Order::getRiderName, rider.getName())
                .set(Order::getCapacityRiskHandledAt, now)
                .set(Order::getCapacityRiskHandledAction, "ASSIGN_RIDER")
                .set(Order::getUpdatedAt, now));

        LogisticsTrace trace = new LogisticsTrace();
        trace.setOrderId(order.getId());
        trace.setNode("运营补派骑手");
        trace.setDescription("平台运营补派骑手：" + nullToEmpty(rider.getName())
                + "（负载 " + (load + 1) + "/" + maxLoad + " 单）");
        trace.setTraceTime(now);
        trace.setCreatedAt(now);
        logisticsTraceMapper.insert(trace);

        if (order.getUserId() != null) {
            notificationService.createOnce(order.getUserId(), "ORDER", "骑手已加急派出",
                    "您的订单 " + order.getOrderNo() + " 已由平台补派骑手 "
                            + nullToEmpty(rider.getName()) + "，承诺送达时间不变。",
                    "CAPACITY_ASSIGN:" + order.getOrderNo() + ":" + System.currentTimeMillis(),
                    "/orders?orderNo=" + order.getOrderNo());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderNo", order.getOrderNo());
        out.put("riderId", rider.getId());
        out.put("riderName", rider.getName());
        out.put("riderPhone", rider.getPhone());
        out.put("load", load + 1);
        out.put("maxLoad", maxLoad);
        out.put("action", "ASSIGN_RIDER");
        out.put("actionText", "已重派");
        out.put("statusText", "已重派");
        out.put("assignedAt", now);
        out.put("riskCleared", true);
        out.put("promiseUnchanged", true);
        out.put("overdueConfirmed", overdue && force);
        out.put("expectedArrivalTime", order.getExpectedArrivalTime());
        out.put("message", "已派单给 " + nullToEmpty(rider.getName()) + "（负载 " + (load + 1)
                + "/" + maxLoad + " 单），承诺送达时间不变");
        return out;
    }

    @Override
    @Transactional
    public Map<String, Object> contactMerchant(String orderNo, String note) {
        Order order = requireOrder(orderNo);
        Merchant merchant = order.getMerchantId() == null ? null : merchantMapper.selectById(order.getMerchantId());
        if (merchant == null) {
            throw new BizException("商家不存在");
        }
        LocalDateTime now = nowSec();
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getCapacityRiskContactedAt, now)
                .set(Order::getCapacityRiskHandledAt, now)
                .set(Order::getCapacityRiskHandledAction, "CONTACT_MERCHANT")
                .set(Order::getUpdatedAt, now));

        boolean notified = merchant.getUserId() != null;
        if (notified) {
            notificationService.createOnce(merchant.getUserId(), "ORDER", "平台运力协办提醒",
                    "订单 " + order.getOrderNo() + " 已承诺半小时达但当前无可派运力，请尽快安排骑手上线。"
                            + (note == null || note.isBlank() ? "" : "备注：" + note.trim()),
                    "CAPACITY_CONTACT:" + order.getOrderNo() + ":" + System.currentTimeMillis(),
                    "/merchant/orders?orderNo=" + order.getOrderNo());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderNo", order.getOrderNo());
        out.put("merchantId", merchant.getId());
        out.put("shopName", merchant.getShopName());
        out.put("contactName", merchant.getContactName());
        out.put("contactPhone", merchant.getContactPhone());
        out.put("notified", notified);
        out.put("note", note == null ? null : note.trim());
        out.put("contactedAt", now);
        out.put("action", "CONTACT_MERCHANT");
        out.put("actionText", "已联系商家");
        out.put("promiseUnchanged", true);
        out.put("message", "已向 " + nullToEmpty(merchant.getShopName()) + " 发送站内通知，并记录联系时间 "
                + now.format(TIME_FMT));
        return out;
    }

    @Override
    @Transactional
    public Map<String, Object> handleRisk(String orderNo, String remark) {
        Order order = requireOrder(orderNo);
        if (!isInRiskList(order)) {
            throw new BizException("该订单当前不在运力风险列表中");
        }
        String text = remark == null ? null : remark.trim();
        if (text != null && text.length() > 200) {
            text = text.substring(0, 200);
        }
        LocalDateTime now = nowSec();
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getCapacityRiskHandledAt, now)
                .set(Order::getCapacityRiskHandledAction, "MARK_HANDLED")
                .set(Order::getCapacityRiskHandledRemark, text)
                .set(Order::getUpdatedAt, now));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderNo", order.getOrderNo());
        out.put("action", "MARK_HANDLED");
        out.put("actionText", "已标记处理");
        out.put("handledAt", now);
        out.put("remark", text);
        out.put("promiseUnchanged", true);
        out.put("riskCleared", true);
        out.put("message", "已标记处理，该单已移出风险列表");
        return out;
    }

    /* ---------------- 内部实现 ---------------- */

    private List<Order> scopeOrders(Long merchantId) {
        return orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getDeliveryMode, DeliveryMode.HALF_HOUR.code())
                .in(Order::getStatus, ACTIVE_STATUSES)
                .eq(merchantId != null, Order::getMerchantId, merchantId)
                .orderByAsc(Order::getId));
    }

    /**
     * 逐单复核。
     *
     * @param clearHandled true=管理端手动复核，先清处置留痕再按最新运力重判；
     *                     false=骑手上下线等自动复核，已处置单保持处置态，不重复打标
     * @return [flagged, rechecked]
     */
    private int[] reconcile(List<Order> orders, boolean clearHandled) {
        int flagged = 0;
        int rechecked = 0;
        for (Order order : orders) {
            try {
            if (clearHandled && order.getCapacityRiskHandledAt() != null) {
                clearHandled(order.getId());
                order.setCapacityRiskHandledAt(null);
                order.setCapacityRiskHandledAction(null);
                order.setCapacityRiskHandledRemark(null);
                order.setCapacityRiskContactedAt(null);
                rechecked++;
            } else if (!clearHandled && order.getCapacityRiskHandledAt() != null) {
                continue;
            }
            Boolean dispatchable = dispatchable(order);
            if (dispatchable == null) {
                // 判定失败：保持现状，既不新打标也不误清已有风险标记
                continue;
            }
            if (!dispatchable) {
                flagged++;
                if (!isRisky(order)) {
                    markRisk(order);
                }
            } else if (isRisky(order)) {
                clearRisk(order);
            }
            } catch (Exception e) {
                log.warn("运力风险逐单复核失败，保持现状 orderNo={}: {}", order.getOrderNo(), e.getMessage());
            }
        }
        return new int[]{flagged, rechecked};
    }

    private void clearHandled(Long orderId) {
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, orderId)
                .set(Order::getCapacityRiskHandledAt, null)
                .set(Order::getCapacityRiskHandledAction, null)
                .set(Order::getCapacityRiskHandledRemark, null)
                .set(Order::getCapacityRiskContactedAt, null));
    }

    /** 地址缺失或无法判定时返回 null（调用方保持现状），避免把数据缺口/瞬时故障误报成运力恢复 */
    private Boolean dispatchable(Order order) {
        try {
            Address address = order.getAddressId() == null ? null
                    : addressMapper.selectById(order.getAddressId());
            return deliveryEligibilityService.hasDispatchableRider(order.getMerchantId(), address);
        } catch (Exception e) {
            log.warn("运力风险复核失败，保留原标记 orderNo={}: {}", order.getOrderNo(), e.getMessage());
            return null;
        }
    }

    private static boolean isRisky(Order order) {
        return Integer.valueOf(1).equals(order.getCapacityRisk());
    }

    private static boolean isInRiskList(Order order) {
        return isRisky(order) && order.getCapacityRiskHandledAt() == null;
    }

    private void markRisk(Order order) {
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getCapacityRisk, 1)
                .set(Order::getCapacityRiskReason, DeliveryReasonCode.NO_RIDER.code())
                .set(Order::getCapacityRiskAt, nowSec()));
    }

    /** 运力恢复：清标记与原因；capacity_risk_at 保留，作为「曾进入风险」的历史痕迹 */
    private void clearRisk(Order order) {
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getCapacityRisk, 0)
                .set(Order::getCapacityRiskReason, null));
    }

    private Order requireOrder(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new BizException("订单号不能为空");
        }
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo.trim()).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        return order;
    }

    private Map<Long, Merchant> merchantMap(List<Order> orders) {
        Set<Long> ids = orders.stream().map(Order::getMerchantId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<Merchant> merchants = merchantMapper.selectBatchIds(ids);
        return merchants == null ? Map.of()
                : merchants.stream().collect(Collectors.toMap(Merchant::getId, Function.identity()));
    }

    private Map<Long, List<Rider>> ridersByMerchant(List<Order> orders) {
        Set<Long> ids = orders.stream().map(Order::getMerchantId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<Rider> riders = riderMapper.selectList(new LambdaQueryWrapper<Rider>()
                .in(Rider::getMerchantId, ids)
                .orderByAsc(Rider::getId));
        if (riders == null || riders.isEmpty()) {
            return Map.of();
        }
        return riders.stream().collect(Collectors.groupingBy(Rider::getMerchantId, HashMap::new, Collectors.toList()));
    }

    /** 骑手在手单数：只统计占用运力的订单状态，与派单口径一致 */
    private Map<Long, Long> riderLoads(Map<Long, List<Rider>> ridersByMerchant) {
        Set<Long> riderIds = ridersByMerchant.values().stream().flatMap(List::stream)
                .map(Rider::getId).filter(java.util.Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (riderIds.isEmpty()) {
            return Map.of();
        }
        List<Order> occupying = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .select(Order::getRiderId)
                .in(Order::getRiderId, riderIds)
                .in(Order::getStatus, RiderCapacity.OCCUPYING_STATUSES));
        Map<Long, Long> loads = new HashMap<>();
        if (occupying != null) {
            for (Order order : occupying) {
                if (order.getRiderId() != null) {
                    loads.merge(order.getRiderId(), 1L, Long::sum);
                }
            }
        }
        return loads;
    }

    private boolean online(Rider rider) {
        return rider != null && !RiderCapacity.OFFLINE.equals(rider.getStatus());
    }

    private Rider findRider(List<Rider> riders, Long riderId) {
        return riders.stream().filter(r -> riderId.equals(r.getId())).findFirst().orElse(null);
    }

    private String businessHours(Merchant merchant) {
        if (merchant.getBusinessStart() == null || merchant.getBusinessEnd() == null) {
            return "";
        }
        return merchant.getBusinessStart().format(BUSINESS_TIME_FMT) + "-"
                + merchant.getBusinessEnd().format(BUSINESS_TIME_FMT);
    }

    private static String statusText(String status) {
        if (status == null) {
            return "";
        }
        // 管理端运力风险与 SLA/工单同口径：统一走运营词典（待发货/配送中/已送达）
        return OrderStatusText.opsText(status);
    }

    private static String deliveryModeText(String mode) {
        if (mode == null) {
            return "";
        }
        return switch (mode) {
            case "HALF_HOUR" -> "半小时达";
            case "STANDARD" -> "标准配送";
            default -> mode;
        };
    }

    private static String merchantStatusText(String auditStatus) {
        if (auditStatus == null) {
            return "未知状态";
        }
        return switch (auditStatus) {
            case "APPROVED" -> "营业中";
            case "PENDING" -> "待审核";
            case "REJECTED" -> "已驳回";
            default -> auditStatus;
        };
    }

    private static String reasonLabel(String reason) {
        if (reason == null) {
            return "无可派运力";
        }
        return DeliveryReasonCode.NO_RIDER.code().equals(reason) ? "无可派运力" : reason;
    }

    private static LocalDateTime nowSec() {
        return LocalDateTime.now().withNano(0);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
