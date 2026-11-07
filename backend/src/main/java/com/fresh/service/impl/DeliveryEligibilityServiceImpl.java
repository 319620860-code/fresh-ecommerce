package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.algorithm.RiderCapacity;
import com.fresh.common.DeliveryMode;
import com.fresh.common.DeliveryReasonCode;
import com.fresh.dto.DeliveryEligibilityVO;
import com.fresh.entity.Address;
import com.fresh.entity.DeliveryZone;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.Rider;
import com.fresh.mapper.DeliveryZoneMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.RiderMapper;
import com.fresh.service.ColdChainZoneService;
import com.fresh.service.DeliveryEligibilityService;
import com.fresh.service.GeoService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 配送资格统一判定实现（P0-2）。
 *
 * <p>旧口径的两个问题都在这里收口：①城市支持半小时达就承诺半小时达，门店半径与坐标是否齐全
 * 完全没参与；②超半径直接抛异常整单失败。现在判定顺序固定，不可达统一降级标准配送并带原因码。</p>
 *
 * <p>运力步骤只做只读预判（不占用骑手），真正占位仍由下单链路 claim 后复核：
 * 预判通过但并发被抢满时，下单链路会把订单降级为 STANDARD + NO_RIDER。</p>
 */
@Service
public class DeliveryEligibilityServiceImpl implements DeliveryEligibilityService {

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private DeliveryZoneMapper deliveryZoneMapper;

    @Autowired
    private ColdChainZoneService coldChainZoneService;

    @Autowired
    private GeoService geoService;

    @Autowired
    private RiderMapper riderMapper;

    @Autowired
    private OrderMapper orderMapper;

    @Override
    public DeliveryEligibilityVO evaluate(Long merchantId, Address address, boolean requireColdChain) {
        return evaluate(merchantId, address, requireColdChain, true);
    }

    @Override
    public DeliveryEligibilityVO evaluate(Long merchantId, Address address, boolean requireColdChain,
                                          boolean checkRiderCapacity) {
        DeliveryEligibilityVO vo = new DeliveryEligibilityVO();
        vo.setMerchantId(merchantId);
        vo.setMode(DeliveryMode.STANDARD.code());
        vo.setModeText(DeliveryMode.STANDARD.label());
        vo.setOrderable(true);
        vo.setColdChainChecked(requireColdChain);

        // 1. 坐标完整性：门店或收货地址任一缺坐标即不可判半小时达（旧实现无坐标也照标 HALF_HOUR）
        Merchant merchant = merchantId == null ? null : merchantMapper.selectById(merchantId);
        if (merchant == null || !hasCoord(merchant.getLatitude(), merchant.getLongitude())
                || address == null || !hasCoord(address.getLatitude(), address.getLongitude())) {
            return standard(vo, DeliveryReasonCode.NO_COORD, null);
        }
        double distance = geoService.haversine(
                merchant.getLatitude().doubleValue(), merchant.getLongitude().doubleValue(),
                address.getLatitude().doubleValue(), address.getLongitude().doubleValue());
        vo.setDistanceKm(BigDecimal.valueOf(distance).setScale(2, RoundingMode.HALF_UP));

        // 2. 门店半径：半径未配置或越界都不承诺半小时达（半径缺失由门店主数据闸门补 RADIUS_MISSING）
        BigDecimal radius = merchant.getDeliveryRadiusKm();
        vo.setRadiusKm(radius);
        if (radius == null || radius.doubleValue() <= 0
                || !geoService.withinRadius(distance, radius.doubleValue())) {
            String detail = radius == null || radius.doubleValue() <= 0
                    ? "门店未配置配送半径"
                    : String.format("直线距离 %.2f km，配送半径 %.2f km", distance, radius.doubleValue());
            return standard(vo, DeliveryReasonCode.OUT_OF_RADIUS, detail);
        }

        // 3. 城市是否有配送区域：城市只决定「能不能配送」，不再单独决定「是否半小时达」
        List<DeliveryZone> zones = deliveryZoneMapper.selectList(null);
        if (!cityHasZone(zones, address.getCity())) {
            vo.setOrderable(false);
            vo.setReasonCode(DeliveryReasonCode.CITY_UNSUPPORTED.code());
            vo.setReasonText(DeliveryReasonCode.CITY_UNSUPPORTED.label());
            vo.setMessage(DeliveryReasonCode.CITY_UNSUPPORTED.message());
            return vo;
        }

        // 4. 区县冷链覆盖：仅冷链单参与（普通单不因区县无冷链能力而被降级）
        if (requireColdChain) {
            ColdChainZoneService.Coverage coverage =
                    coldChainZoneService.evaluate(address.getCity(), address.getDistrict());
            if (!coverage.covered()) {
                return standard(vo, DeliveryReasonCode.DISTRICT_UNSUPPORTED, coverage.reason());
            }
        }

        // 5. 营业时段：门店未开通半小时达不视为「降级」，不返回原因码
        if (!Integer.valueOf(1).equals(merchant.getHalfHourEnabled())) {
            vo.setMessage("商家未开通半小时达，" + DeliveryMode.STANDARD.label());
            return vo;
        }
        LocalTime start = merchant.getBusinessStart() == null ? LocalTime.of(8, 0) : merchant.getBusinessStart();
        LocalTime end = merchant.getBusinessEnd() == null ? LocalTime.of(22, 0) : merchant.getBusinessEnd();
        LocalTime now = LocalTime.now();
        if (now.isBefore(start) || now.isAfter(end)) {
            return standard(vo, DeliveryReasonCode.OFF_HOURS,
                    "营业时段 " + start + "-" + end);
        }

        // 6. 运力可派：平台运力渠道走 mock 发单兜底，不参与自有骑手池预判
        if (checkRiderCapacity && isSelfChannel(merchant)) {
            int etaMinutes = geoService.etaMinutes(distance, true);
            if (!canDispatch(merchantId, address, etaMinutes)) {
                return standard(vo, DeliveryReasonCode.NO_RIDER, null);
            }
        }

        vo.setMode(DeliveryMode.HALF_HOUR.code());
        vo.setModeText(DeliveryMode.HALF_HOUR.label());
        vo.setReasonCode(null);
        vo.setReasonText(null);
        vo.setMessage(DeliveryMode.HALF_HOUR.label());
        return vo;
    }

    @Override
    public boolean hasDispatchableRider(Long merchantId, Address address) {
        Merchant merchant = merchantId == null ? null : merchantMapper.selectById(merchantId);
        // 平台运力渠道不走自有骑手池，不视为运力缺口
        if (merchant == null || !isSelfChannel(merchant)) {
            return true;
        }
        // 门店缺坐标算不出距离，无法判定，不打标
        if (!hasCoord(merchant.getLatitude(), merchant.getLongitude())) {
            return true;
        }
        boolean addressLocated = address != null
                && hasCoord(address.getLatitude(), address.getLongitude());
        if (!addressLocated) {
            // 地址被删除/缺坐标：退化为只看「在线 + 并单余量」，仍有人则不打标
            return anyAvailableRider(merchantId);
        }
        double distance = geoService.haversine(
                merchant.getLatitude().doubleValue(), merchant.getLongitude().doubleValue(),
                address.getLatitude().doubleValue(), address.getLongitude().doubleValue());
        return canDispatch(merchantId, address, geoService.etaMinutes(distance, true));
    }

    /** 无收货坐标时的降级判定：本店是否还有在线且有并单余量的骑手（不看半径与 ETA） */
    private boolean anyAvailableRider(Long merchantId) {
        List<Rider> pool = riderMapper.selectList(new LambdaQueryWrapper<Rider>()
                .eq(Rider::getMerchantId, merchantId));
        if (pool == null || pool.isEmpty()) {
            return false;
        }
        Map<Long, Long> activeByRider = occupyingCounts(merchantId);
        for (Rider rider : pool) {
            if (RiderCapacity.OFFLINE.equals(rider.getStatus())) {
                continue;
            }
            if (RiderCapacity.hasHeadroom(activeByRider.getOrDefault(rider.getId(), 0L),
                    RiderCapacity.normalizeMaxLoad(rider.getMaxLoad()))) {
                return true;
            }
        }
        return false;
    }

    /** 降级标准配送并带原因码；extra 为可选的证据说明（距离/半径/时段等） */
    private DeliveryEligibilityVO standard(DeliveryEligibilityVO vo, DeliveryReasonCode code, String extra) {
        vo.setMode(DeliveryMode.STANDARD.code());
        vo.setModeText(DeliveryMode.STANDARD.label());
        vo.setReasonCode(code.code());
        vo.setReasonText(code.label());
        vo.setMessage(extra == null || extra.isBlank() ? code.message() : code.message() + "（" + extra + "）");
        return vo;
    }

    /** 坐标必须齐全且落在合法范围（经纬度互换/越界的脏数据按不可判定处理） */
    static boolean hasCoord(BigDecimal latitude, BigDecimal longitude) {
        return latitude != null && longitude != null
                && latitude.abs().compareTo(BigDecimal.valueOf(90)) <= 0
                && longitude.abs().compareTo(BigDecimal.valueOf(180)) <= 0;
    }

    /** 与 calcFreight 同款双向包含匹配（「成都市」↔「成都」） */
    static boolean cityHasZone(List<DeliveryZone> zones, String city) {
        if (zones == null || city == null || city.isBlank()) {
            return false;
        }
        String c = city.trim();
        return zones.stream().anyMatch(z -> z.getCity() != null && !z.getCity().isBlank()
                && (c.contains(z.getCity().trim()) || z.getCity().trim().contains(c)));
    }

    /** 未显式配置渠道时按 SELF 理解（与订单 delivery_channel 的历史口径一致） */
    private static boolean isSelfChannel(Merchant merchant) {
        return !"PLATFORM".equals(merchant.getDeliveryChannel());
    }

    /**
     * 只读判断「是否存在可派骑手」：在线 + 有并单余量 + 收货地址在服务半径内 + 赶得上 30 分钟承诺。
     * 不占用运力，占位与并发复核由 RiderCapacityService#claim 负责。
     */
    private boolean canDispatch(Long merchantId, Address address, int etaMinutes) {
        List<Rider> pool = riderMapper.selectList(new LambdaQueryWrapper<Rider>()
                .eq(Rider::getMerchantId, merchantId)
                .orderByAsc(Rider::getId));
        if (pool == null || pool.isEmpty()) {
            return false;
        }
        Map<Long, Long> activeByRider = occupyingCounts(merchantId);
        double lat = address.getLatitude().doubleValue();
        double lng = address.getLongitude().doubleValue();
        List<RiderCapacity.Candidate> candidates = new ArrayList<>(pool.size());
        for (Rider rider : pool) {
            double riderDistance = rider.getLatitude() == null || rider.getLongitude() == null
                    ? Double.NaN
                    : geoService.haversine(lat, lng, rider.getLatitude().doubleValue(),
                    rider.getLongitude().doubleValue());
            candidates.add(new RiderCapacity.Candidate(rider.getId(), rider.getStatus(),
                    activeByRider.getOrDefault(rider.getId(), 0L),
                    RiderCapacity.normalizeMaxLoad(rider.getMaxLoad()),
                    riderDistance, RiderCapacity.normalizeRadiusKm(rider.getServiceRadiusKm()),
                    etaMinutes, 30));
        }
        return RiderCapacity.chooseBest(candidates).assigned();
    }

    /** 本店在途订单按骑手计数（与 RiderCapacityService 同口径） */
    private Map<Long, Long> occupyingCounts(Long merchantId) {
        List<Order> orders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getMerchantId, merchantId)
                .isNotNull(Order::getRiderId)
                .in(Order::getStatus, RiderCapacity.OCCUPYING_STATUSES));
        Map<Long, Long> counts = new LinkedHashMap<>();
        if (orders == null) {
            return counts;
        }
        for (Order order : orders) {
            counts.merge(order.getRiderId(), 1L, Long::sum);
        }
        return counts;
    }
}
