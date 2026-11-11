package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.DispatchMapVO;
import com.fresh.entity.Address;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.Rider;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.RiderMapper;
import com.fresh.service.AmapWebService;
import com.fresh.service.GeoService;
import com.fresh.service.NotificationService;
import com.fresh.service.OrderStateMachine;
import com.fresh.service.PlatformDeliveryService;
import com.fresh.service.RiderCapacityService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 履约派单职责：重新派单、降级平台运力、定时自动补派、派单时效补算与配送地图数据。
 *
 * <p>发货（LogisticsService）与超期自动确认收货（AutoReceiveTask）本就是独立实现，不并入本类；
 * {@code OrderServiceImpl} 保留对外门面，负责把派单结果组装成 {@code OrderVO} 返回。</p>
 */
@Service
public class DeliveryService {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(DeliveryService.class);

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private AddressMapper addressMapper;

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private RiderMapper riderMapper;

    @Autowired
    private GeoService geoService;

    @Autowired
    private RiderCapacityService riderCapacityService;

    @Autowired
    private PlatformDeliveryService platformDeliveryService;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private AmapWebService amapWebService;

    @Autowired
    private OrderStateMachine orderStateMachine;

    public void redispatch(Long merchantId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !order.getMerchantId().equals(merchantId)) {
            throw new BizException("订单不存在或无权操作");
        }
        if ("DROPSHIP".equals(order.getFulfillmentMode())) {
            throw new BizException("产地直发订单由供应商履约，不参与本地骑手/平台派单");
        }
        if ("PLATFORM".equals(order.getDeliveryChannel())) {
            throw new BizException("平台运力单由平台派送，无需重新派单");
        }
        if (order.getRiderId() != null) {
            throw new BizException("该订单已挂上骑手（" + order.getRiderName() + "），无需重新派单");
        }
        String status = order.getStatus();
        if (!"CREATED".equals(status) && !"PAID".equals(status)) {
            throw new BizException("当前状态不支持重新派单，仅待支付/待发货订单可重派");
        }
        Address address = order.getAddressId() == null ? null : addressMapper.selectById(order.getAddressId());
        if (address == null || address.getLatitude() == null || address.getLongitude() == null) {
            throw new BizException("订单收货地址缺少坐标，无法参与派单");
        }
        // ETA 口径与自动补派共用同一个方法，避免「手动派得出去、定时任务永远跳过」两套判据漂移
        boolean halfHour = "HALF_HOUR".equals(order.getDeliveryMode());
        Integer etaMinutes = resolveDispatchEta(order, address);
        if (etaMinutes == null) {
            throw new BizException("订单缺少配送距离快照，且商家或收货坐标不全，无法估算送达时效");
        }
        // 复用调度引擎（论文 4.4）：四硬门槛 + 就近 + 行锁复核，成功即占用运力并回写骑手
        RiderCapacityService.ClaimOutcome claimed = riderCapacityService.claim(merchantId,
                address.getLatitude().doubleValue(), address.getLongitude().doubleValue(),
                etaMinutes, halfHour ? 30 : 0);
        if (claimed.rider() == null) {
            // 失败原因已由 claim 记入本店 lastDegrade（运力卡同步可见），这里透传给商家。
            // 结构性原因（超服务半径 / 本店无骑手）不是运力波动，重试同一套硬门槛永远失败，
            // 要明确把商家引导到降级或退款终态，避免「一直点重新派单」。
            String hint = (claimed.reason() != null && !claimed.reason().recoverable())
                    ? "；该原因属结构性不可派，重试无效，请改用「转平台运力」或「取消订单」全额退款"
                    : "";
            throw new BizException("仍未挂上骑手：" + claimed.detail() + hint);
        }
        order.setRiderId(claimed.rider().getId());
        order.setRiderName(claimed.rider().getName());
        orderMapper.updateById(order);
    }

    public void fallbackToPlatform(Long merchantId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !order.getMerchantId().equals(merchantId)) {
            throw new BizException("订单不存在或无权操作");
        }
        if ("DROPSHIP".equals(order.getFulfillmentMode())) {
            throw new BizException("产地直发订单由供应商履约，不参与本地骑手/平台派单");
        }
        if ("PLATFORM".equals(order.getDeliveryChannel()) || order.getPlatformShipNo() != null) {
            throw new BizException("该订单已转平台运力，无需重复操作");
        }
        if (order.getRiderId() != null) {
            throw new BizException("该订单已挂上骑手，无需转平台运力");
        }
        if (!"PAID".equals(order.getStatus())) {
            throw new BizException("仅已支付且未发货的订单可转平台运力；待支付订单超时会自动取消");
        }
        doFallback(order);
    }

    /**
     * 自有运力结构性不可派时的降级内核：CAS 抢占 → 平台发单 → 幂等站内信。
     * 手动按钮与自动补派任务共用，保证两条路径行为一致；平台不可用时回滚渠道，
     * 把订单留给超时终态任务关单退款，不留下「渠道是 PLATFORM 却没有运单」的脏状态。
     */
    private void doFallback(Order order) {
        int switched = orderStateMachine.switchToPlatform(order);
        if (switched == 0) {
            throw new BizException("订单状态已变更（可能刚挂上骑手），请刷新后重试");
        }
        try {
            platformDeliveryService.dispatch(order);
        } catch (RuntimeException e) {
            orderStateMachine.rollbackPlatform(order);
            throw new BizException("平台运力发单失败：" + e.getMessage()
                    + "；可稍后重试，或取消订单全额退款");
        }
        notificationService.createOnce(order.getUserId(), "ORDER", "配送已转平台运力",
                "订单 " + order.getOrderNo() + " 超出本店骑手服务半径，已改由平台骑手配送，请留意配送进度。",
                "DISPATCH_FALLBACK:" + order.getOrderNo(), "/order/" + order.getOrderNo());
        log.info("超半径订单降级平台运力: orderNo={} merchantId={}", order.getOrderNo(), order.getMerchantId());
    }

    public int autoRetryDispatch() {
        // 下单瞬间调度未命中的自有单（含历史 null 渠道行）：未挂骑手 + 待支付/待发货
        List<Order> pending = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .isNull(Order::getRiderId)
                .and(w -> w.ne(Order::getDeliveryChannel, "PLATFORM").or().isNull(Order::getDeliveryChannel))
                // 不可派发类型在 SQL 内排除：产地直发不占用本地运力，留在窗口里只会占满
                // limit 50 让后面的可派单永远轮不到（队首饥饿）。
                .and(w -> w.ne(Order::getFulfillmentMode, "DROPSHIP").or().isNull(Order::getFulfillmentMode))
                // 无坐标单同样在 SQL 内排除，避免固定窗口被永久不可派的单占住
                .inSql(Order::getAddressId,
                        "select id from address where latitude is not null and longitude is not null")
                .in(Order::getStatus, "CREATED", "PAID")
                .orderByAsc(Order::getId)
                .last("limit 50"));
        int n = 0;
        int skipped = 0;
        int degraded = 0;
        int structural = 0;
        for (Order order : pending) {
            Address address = order.getAddressId() == null ? null : addressMapper.selectById(order.getAddressId());
            if (address == null || address.getLatitude() == null || address.getLongitude() == null) {
                // SQL 已过滤；地址在查询后被删除时兜底跳过
                skipped++;
                continue;
            }
            // 与 redispatch 同一个方法：时效快照缺失就按商家↔收货坐标现算，不再静默跳过
            boolean halfHour = "HALF_HOUR".equals(order.getDeliveryMode());
            Integer etaMinutes = resolveDispatchEta(order, address);
            if (etaMinutes == null) {
                skipped++;
                continue;
            }
            RiderCapacityService.ClaimOutcome claimed = riderCapacityService.claim(order.getMerchantId(),
                    address.getLatitude().doubleValue(), address.getLongitude().doubleValue(),
                    etaMinutes, halfHour ? 30 : 0);
            if (claimed.rider() != null) {
                order.setRiderId(claimed.rider().getId());
                order.setRiderName(claimed.rider().getName());
                orderMapper.updateById(order);
                n++;
                continue;
            }
            // 结构性不可派（超服务半径 / 本店无骑手）：每分钟重试同一套硬门槛永远不会成功，
            // 已支付单直接降级平台运力；平台也不可用时不再重试，交给超时终态任务关单退款。
            if (claimed.reason() != null && !claimed.reason().recoverable()) {
                structural++;
                // 剧本化演示单是答辩锚点：不自动改渠道、不发平台运单，
                // 商家仍可在订单页手动点「转平台运力」演示降级。
                boolean scripted = order.getOrderNo() != null && order.getOrderNo().startsWith("FDEMO");
                if ("PAID".equals(order.getStatus()) && order.getPlatformShipNo() == null && !scripted) {
                    try {
                        doFallback(order);
                        degraded++;
                    } catch (RuntimeException e) {
                        log.warn("结构性未派单降级失败 orderNo={}: {}", order.getOrderNo(), e.getMessage());
                    }
                }
            }
        }
        if (skipped > 0 || structural > 0) {
            log.info("自有运力自动补派: 扫描 {} 单，补派 {} 单，跳过 {} 单（坐标/时效不全），"
                            + "结构性不可派 {} 单（降级平台运力 {} 单，其余留给超时终态）",
                    pending.size(), n, skipped, structural, degraded);
        }
        return n;
    }

    /**
     * 派单用送达时效：优先下单快照，其次距离快照，最后按商家坐标↔收货坐标现算。
     * 返回 null 表示坐标不全、无法估时效，由调用方决定报错还是跳过。
     */
    public Integer resolveDispatchEta(Order order, Address address) {
        Integer etaMinutes = order.getEtaMinutes();
        if (etaMinutes != null && etaMinutes > 0) {
            return etaMinutes;
        }
        boolean halfHour = "HALF_HOUR".equals(order.getDeliveryMode());
        BigDecimal distanceKm = order.getDeliveryDistanceKm();
        if (distanceKm == null || distanceKm.doubleValue() <= 0) {
            Merchant merchant = order.getMerchantId() == null ? null : merchantMapper.selectById(order.getMerchantId());
            if (merchant == null || merchant.getLatitude() == null || merchant.getLongitude() == null
                    || address == null || address.getLatitude() == null || address.getLongitude() == null) {
                return null;
            }
            double km = geoService.haversine(merchant.getLatitude().doubleValue(), merchant.getLongitude().doubleValue(),
                    address.getLatitude().doubleValue(), address.getLongitude().doubleValue());
            distanceKm = BigDecimal.valueOf(km);
        }
        return geoService.etaMinutes(distanceKm.doubleValue(), halfHour);
    }

    public DispatchMapVO dispatchMap(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("订单不存在或无权查看");
        }
        DispatchMapVO vo = new DispatchMapVO();
        vo.setDistanceKm(order.getDeliveryDistanceKm());
        vo.setEtaMinutes(order.getEtaMinutes());

        // 门店（含配送半径，画地理围栏圈）
        Merchant merchant = merchantMapper.selectById(order.getMerchantId());
        if (merchant != null && merchant.getLatitude() != null && merchant.getLongitude() != null) {
            DispatchMapVO.MerchantPoint mp = new DispatchMapVO.MerchantPoint();
            mp.setName(merchant.getShopName());
            mp.setLatitude(merchant.getLatitude());
            mp.setLongitude(merchant.getLongitude());
            mp.setRadiusKm(merchant.getDeliveryRadiusKm());
            vo.setMerchant(mp);
        }

        // 收货地址：优先用下单时记录的 addressId，兜底按收货人+电话匹配当前地址
        Address address = null;
        if (order.getAddressId() != null) {
            address = addressMapper.selectById(order.getAddressId());
        }
        if (address == null) {
            address = addressMapper.selectOne(new LambdaQueryWrapper<Address>()
                    .eq(Address::getUserId, order.getUserId())
                    .eq(Address::getReceiver, order.getReceiverName())
                    .eq(Address::getPhone, order.getReceiverPhone())
                    .last("limit 1"));
        }
        if (address != null && address.getLatitude() != null && address.getLongitude() != null) {
            DispatchMapVO.AddressPoint ap = new DispatchMapVO.AddressPoint();
            ap.setText(order.getReceiverAddress());
            ap.setLatitude(address.getLatitude());
            ap.setLongitude(address.getLongitude());
            vo.setAddress(ap);
        }

        // 调度骑手（就近匹配结果）：只有已发货才把骑手位置下发，
        // 付款后只是「已调度」，货还在店里备着，提前画骑手会与订单进度自相矛盾
        boolean shipped = "SHIPPED".equals(order.getStatus()) || "DELIVERED".equals(order.getStatus())
                || "COMPLETED".equals(order.getStatus());
        if (shipped && order.getRiderId() != null) {
            Rider rider = riderMapper.selectById(order.getRiderId());
            if (rider != null) {
                DispatchMapVO.RiderPoint rp = new DispatchMapVO.RiderPoint();
                rp.setName(rider.getName());
                rp.setLatitude(rider.getLatitude());
                rp.setLongitude(rider.getLongitude());
                rp.setStatus(rider.getStatus());
                vo.setRider(rp);
            }
        }

        // 真实驾车路径（高德 Web 服务）：仅门店/收货坐标齐全时计算，失败时前端回退直线
        if (merchant != null && merchant.getLatitude() != null && merchant.getLongitude() != null
                && address != null && address.getLatitude() != null && address.getLongitude() != null) {
            AmapWebService.RouteResult route = amapWebService.driving(
                    merchant.getLongitude().doubleValue(), merchant.getLatitude().doubleValue(),
                    address.getLongitude().doubleValue(), address.getLatitude().doubleValue());
            if (route != null && !route.polyline().isEmpty()) {
                DispatchMapVO.RouteInfo ri = new DispatchMapVO.RouteInfo();
                ri.setDistanceKm(BigDecimal.valueOf(route.distanceKm()));
                ri.setDurationMinutes(route.durationMinutes());
                ri.setSource("amap");
                ri.setPolyline(route.polyline());
                vo.setRoute(ri);
            }
        }

        // 骑手位置：有真实路网时按「已发货时长 ÷ 预计时长」沿路径插值，让地图上的人真的在走；
        // 没有路径可插值才回落到骑手表里的登记坐标
        if (vo.getRider() != null && vo.getRoute() != null
                && vo.getRoute().getPolyline() != null && !vo.getRoute().getPolyline().isEmpty()
                && order.getShipTime() != null) {
            int eta = order.getEtaMinutes() == null || order.getEtaMinutes() <= 0
                    ? Math.max(1, vo.getRoute().getDurationMinutes() == null ? 30 : vo.getRoute().getDurationMinutes())
                    : order.getEtaMinutes();
            long elapsedMin = java.time.Duration.between(order.getShipTime(), LocalDateTime.now()).toMinutes();
            double ratio = Math.max(0, Math.min(1, elapsedMin / (double) eta));
            double[] pt = AmapWebService.interpolate(vo.getRoute().getPolyline(), ratio);
            if (pt != null) {
                vo.getRider().setLatitude(BigDecimal.valueOf(pt[1]).setScale(6, java.math.RoundingMode.HALF_UP));
                vo.getRider().setLongitude(BigDecimal.valueOf(pt[0]).setScale(6, java.math.RoundingMode.HALF_UP));
                vo.getRider().setProgress(Math.round(ratio * 100) / 100.0);
                vo.getRider().setPositionSource("route");
            }
        }
        return vo;
    }

}
