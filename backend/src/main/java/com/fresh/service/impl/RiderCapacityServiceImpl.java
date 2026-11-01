package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.algorithm.RiderCapacity;
import com.fresh.common.BizException;
import com.fresh.dto.RiderCapacityVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.Rider;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.RiderMapper;
import com.fresh.service.GeoService;
import com.fresh.service.RiderCapacityService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 骑手运力占用实现（并单容量 + 服务半径 + 时效可行性）。
 *
 * <p><b>为什么用行锁而不是状态位 CAS</b>：并单口径下一个骑手可同时承载多单，
 * 「数在途单 → 判余量 → 占位」是 check-then-act，两名顾客并发下单会同时通过余量校验，
 * 把该骑手压成超负荷。这里按候选顺序对骑手行 {@code SELECT ... FOR UPDATE}，
 * 锁内重新计数，确保容量约束在临界区内成立（与券模板、卡密批次同一手法）。</p>
 *
 * <p><b>运力事实以订单为准</b>：{@code rider.status} 只是加速派单的标记，可能在异常路径下漏更新。
 * 每次派单/看板都先按在途订单数纠偏（OFFLINE 除外，那是骑手自报状态），因此不会出现运力永久流失。</p>
 */
@Service
public class RiderCapacityServiceImpl implements RiderCapacityService {

    private static final Logger log = LoggerFactory.getLogger(RiderCapacityServiceImpl.class);

    @Autowired
    private RiderMapper riderMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private GeoService geoService;

    /** 本店最近一次「没挂上骑手」的原因，供运力页向商家解释；成功派单即清除 */
    private final Map<Long, String> lastDegrade = new ConcurrentHashMap<>();

    @Override
    public ClaimOutcome claim(Long merchantId, double lat, double lng, int etaMinutes, int promiseMinutes) {
        if (merchantId == null) {
            return ClaimOutcome.none(RiderCapacity.Reason.NO_RIDER_POOL, "订单缺少商家归属，不参与派单");
        }
        List<Rider> pool = riderMapper.selectList(new LambdaQueryWrapper<Rider>()
                .eq(Rider::getMerchantId, merchantId)
                .orderByAsc(Rider::getId));
        if (pool.isEmpty()) {
            lastDegrade.put(merchantId, "本店暂无骑手运力记录");
            return ClaimOutcome.none(RiderCapacity.Reason.NO_RIDER_POOL, "本店暂无骑手运力记录");
        }
        Map<Long, List<Order>> occupying = occupyingByRider(merchantId);
        recoverStaleFlags(pool, occupying);

        List<RiderCapacity.Candidate> candidates = new ArrayList<>();
        for (Rider r : pool) {
            double distance = (r.getLatitude() == null || r.getLongitude() == null)
                    ? Double.NaN
                    : geoService.haversine(lat, lng, r.getLatitude().doubleValue(), r.getLongitude().doubleValue());
            candidates.add(new RiderCapacity.Candidate(r.getId(), r.getStatus(),
                    occupying.getOrDefault(r.getId(), List.of()).size(),
                    RiderCapacity.normalizeMaxLoad(r.getMaxLoad()),
                    distance, RiderCapacity.normalizeRadiusKm(r.getServiceRadiusKm()),
                    etaMinutes, promiseMinutes));
        }
        // 先按时效可行的候选派单；只剩「半径内但赶不上承诺时间」的骑手时，
        // 按超时风险最小的顺序兜底派单（不派等于没人送，比轻微超时更糟）
        List<RiderCapacity.Candidate> ordered = new ArrayList<>(RiderCapacity.rankEligible(candidates));
        ordered.addAll(RiderCapacity.rankAtRisk(candidates));
        for (RiderCapacity.Candidate c : ordered) {
            Rider locked = riderMapper.selectByIdForUpdate(c.riderId());
            if (locked == null || RiderCapacity.OFFLINE.equals(locked.getStatus())) {
                continue;
            }
            long active = occupyingCount(locked.getId());
            int maxLoad = RiderCapacity.normalizeMaxLoad(locked.getMaxLoad());
            if (!RiderCapacity.hasHeadroom(active, maxLoad)) {
                continue; // 锁内复核：已被并发订单占满，顺延下一名候选
            }
            String want = RiderCapacity.expectedStatus(active + 1, maxLoad);
            riderMapper.update(null, new LambdaUpdateWrapper<Rider>()
                    .eq(Rider::getId, locked.getId())
                    .ne(Rider::getStatus, want)
                    .set(Rider::getStatus, want));
            locked.setStatus(want);
            lastDegrade.remove(merchantId);
            boolean atRisk = !RiderCapacity.canMeetPromise(c);
            if (atRisk) {
                log.warn("超时风险派单 riderId={} 在途 {}/{} 距离 {} km 预计超承诺 {} 分钟", locked.getId(), active + 1,
                        maxLoad, String.format("%.2f", c.distanceKm()), RiderCapacity.riskMinutes(c));
            } else {
                log.info("派单命中 riderId={} 在途 {}/{} 距离 {} km", locked.getId(), active + 1, maxLoad,
                        String.format("%.2f", c.distanceKm()));
            }
            return new ClaimOutcome(locked,
                    atRisk ? RiderCapacity.Reason.ASSIGNED_AT_RISK : RiderCapacity.Reason.ASSIGNED,
                    String.format("%s就近命中，距离 %.2f km", atRisk ? "超时风险兜底：" : "", c.distanceKm()));
        }
        RiderCapacity.Choice rejection = RiderCapacity.chooseBest(candidates);
        String detail = rejection.detail();
        lastDegrade.put(merchantId, detail);
        log.info("未挂骑手 merchantId={} 原因={} 说明={}", merchantId, rejection.reason(), detail);
        return ClaimOutcome.none(rejection.reason(), detail);
    }

    @Override
    public void release(Long riderId) {
        if (riderId == null) {
            return;
        }
        long inFlight = occupyingCount(riderId);
        Rider rider = riderMapper.selectById(riderId);
        if (rider == null || RiderCapacity.OFFLINE.equals(rider.getStatus())) {
            return; // 骑手自报未上线，状态归骑手端管
        }
        String want = RiderCapacity.expectedStatus(inFlight, RiderCapacity.normalizeMaxLoad(rider.getMaxLoad()));
        riderMapper.update(null, new LambdaUpdateWrapper<Rider>()
                .eq(Rider::getId, riderId)
                .ne(Rider::getStatus, want)
                .set(Rider::getStatus, want));
    }

    @Override
    public RiderCapacityVO overview(Long merchantId) {
        List<Rider> pool = merchantId == null ? List.of() : riderMapper.selectList(
                new LambdaQueryWrapper<Rider>()
                        .eq(Rider::getMerchantId, merchantId)
                        .orderByAsc(Rider::getId));
        Map<Long, List<Order>> occupying = merchantId == null
                ? Map.of() : occupyingByRider(merchantId);
        recoverStaleFlags(pool, occupying);

        RiderCapacityVO vo = new RiderCapacityVO();
        vo.setTotal(pool.size());
        int idle = 0;
        int inFlight = 0;
        int capacity = 0;
        List<RiderCapacityVO.Rider> rows = new ArrayList<>();
        for (Rider r : pool) {
            List<Order> orders = occupying.getOrDefault(r.getId(), List.of());
            int maxLoad = RiderCapacity.normalizeMaxLoad(r.getMaxLoad());
            boolean available = !RiderCapacity.OFFLINE.equals(r.getStatus())
                    && RiderCapacity.hasHeadroom(orders.size(), maxLoad);
            inFlight += orders.size();
            capacity += maxLoad;
            if (available) {
                idle++;
            }
            RiderCapacityVO.Rider row = new RiderCapacityVO.Rider();
            row.setId(r.getId());
            row.setName(r.getName());
            row.setPhone(r.getPhone());
            row.setStatus(r.getStatus());
            row.setActiveOrders(orders.size());
            row.setMaxLoad(maxLoad);
            row.setHeadroom(Math.max(0, maxLoad - orders.size()));
            row.setServiceRadiusKm(r.getServiceRadiusKm());
            row.setUserId(r.getUserId());
            row.setLatitude(r.getLatitude());
            row.setLongitude(r.getLongitude());
            row.setLatestOrderNo(orders.isEmpty() ? null : orders.get(0).getOrderNo());
            rows.add(row);
        }
        vo.setIdle(idle);
        vo.setBusy(pool.size() - idle);
        vo.setInFlightOrders(inFlight);
        vo.setTotalCapacity(capacity);
        vo.setFreeCapacity(Math.max(0, capacity - inFlight));
        vo.setDegradeReason(merchantId == null ? null : lastDegrade.get(merchantId));
        vo.setRiders(rows);
        vo.setNote(String.format("运力口径：在线骑手按并单容量承载（每人上限见「在途/上限」），下单即占用，"
                + "完成收货/取消/全额退款后释放；派单依次要求在线、有余量、收货地址在服务半径内、"
                + "赶得上承诺时间，命中者里就近取一人。当前总容量 %d，剩余 %d。",
                capacity, Math.max(0, capacity - inFlight)));
        return vo;
    }

    @Override
    public RiderCapacityVO overviewByUser(Long userId) {
        return overview(resolveMerchantId(userId));
    }

    // ---------- 内部 ----------

    /** 某骑手名下仍需履约的订单数 */
    private long occupyingCount(Long riderId) {
        Long n = orderMapper.selectCount(new LambdaQueryWrapper<Order>()
                .eq(Order::getRiderId, riderId)
                .in(Order::getStatus, RiderCapacity.OCCUPYING_STATUSES));
        return n == null ? 0 : n;
    }

    /** 本店在途订单按骑手分组（按订单 id 倒序，首元素即最近一单） */
    private Map<Long, List<Order>> occupyingByRider(Long merchantId) {
        List<Order> orders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getMerchantId, merchantId)
                .isNotNull(Order::getRiderId)
                .in(Order::getStatus, RiderCapacity.OCCUPYING_STATUSES)
                .orderByDesc(Order::getId));
        Map<Long, List<Order>> grouped = new LinkedHashMap<>();
        for (Order o : orders) {
            grouped.computeIfAbsent(o.getRiderId(), k -> new ArrayList<>()).add(o);
        }
        return grouped;
    }

    /** 按在途订单纠偏状态位（OFFLINE 除外），并同步内存视图避免二次查询 */
    private void recoverStaleFlags(List<Rider> pool, Map<Long, List<Order>> occupying) {
        List<RiderCapacity.Load> loads = new ArrayList<>(pool.size());
        for (Rider r : pool) {
            loads.add(new RiderCapacity.Load(r.getId(), r.getStatus(),
                    occupying.getOrDefault(r.getId(), List.of()).size(),
                    RiderCapacity.normalizeMaxLoad(r.getMaxLoad())));
        }
        for (RiderCapacity.Load l : RiderCapacity.driftedLoads(loads)) {
            String expected = RiderCapacity.expectedStatus(l.activeOrders(), l.maxLoad());
            riderMapper.update(null, new LambdaUpdateWrapper<Rider>()
                    .eq(Rider::getId, l.riderId())
                    .ne(Rider::getStatus, expected)
                    .set(Rider::getStatus, expected));
            for (Rider r : pool) {
                if (r.getId() != null && r.getId() == l.riderId()) {
                    r.setStatus(expected);
                }
            }
        }
    }

    /** 由 userId 解析商家 id，并校验审核状态 */
    private Long resolveMerchantId(Long userId) {
        Merchant m = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId).last("limit 1"));
        if (m == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用商家中心");
        }
        return m.getId();
    }
}
