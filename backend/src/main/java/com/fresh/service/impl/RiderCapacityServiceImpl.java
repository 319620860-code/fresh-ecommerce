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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 骑手运力占用实现。
 *
 * <p><b>为什么用 CAS 抢占而不是「先查再改」</b>：同一商圈多单并发下单时，
 * 「查到空闲→写入订单」之间存在窗口，两个订单会抢到同一名骑手。这里把
 * IDLE→DISPATCHED 交给一条带状态条件的 UPDATE 做原子抢占，抢不到就返回 null
 * （该单不挂骑手，不阻塞下单）。</p>
 *
 * <p><b>运力事实以订单为准</b>：{@code rider.status} 只是加速派单的标记，可能在异常路径
 * 下漏更新。每次派单/看板都先按在途订单数纠偏（有标记无在途单→置回空闲），
 * 因此不会出现运力永久流失。</p>
 */
@Service
public class RiderCapacityServiceImpl implements RiderCapacityService {

    @Autowired
    private RiderMapper riderMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private GeoService geoService;

    @Override
    public Rider claim(Long merchantId, double lat, double lng) {
        if (merchantId == null) {
            return null;
        }
        List<Rider> pool = riderMapper.selectList(new LambdaQueryWrapper<Rider>()
                .eq(Rider::getMerchantId, merchantId)
                .orderByAsc(Rider::getId));
        if (pool.isEmpty()) {
            return null;
        }
        Map<Long, List<Order>> occupying = occupyingByRider(merchantId);
        recoverStaleFlags(pool, occupying);

        List<RiderCapacity.Candidate> candidates = new ArrayList<>();
        for (Rider r : pool) {
            if (!RiderCapacity.IDLE.equals(r.getStatus())) {
                continue;
            }
            if (r.getLatitude() == null || r.getLongitude() == null) {
                continue; // 坐标缺失无法就近匹配，跳过（不参与派单）
            }
            double distance = geoService.haversine(lat, lng,
                    r.getLatitude().doubleValue(), r.getLongitude().doubleValue());
            long active = occupying.getOrDefault(r.getId(), List.of()).size();
            candidates.add(new RiderCapacity.Candidate(r.getId(), r.getStatus(), active, distance));
        }
        Long chosen = RiderCapacity.chooseNearestIdle(candidates);
        if (chosen == null) {
            return null;
        }
        int taken = riderMapper.update(null, new LambdaUpdateWrapper<Rider>()
                .eq(Rider::getId, chosen)
                .eq(Rider::getStatus, RiderCapacity.IDLE)
                .set(Rider::getStatus, RiderCapacity.DISPATCHED));
        if (taken == 0) {
            return null; // 并发下已被其他订单抢占：本单不挂骑手
        }
        return riderMapper.selectById(chosen);
    }

    @Override
    public void release(Long riderId) {
        if (riderId == null) {
            return;
        }
        Long inFlight = orderMapper.selectCount(new LambdaQueryWrapper<Order>()
                .eq(Order::getRiderId, riderId)
                .in(Order::getStatus, RiderCapacity.OCCUPYING_STATUSES));
        if (inFlight != null && inFlight > 0) {
            return; // 该骑手名下仍有待履约订单，保持占用
        }
        riderMapper.update(null, new LambdaUpdateWrapper<Rider>()
                .eq(Rider::getId, riderId)
                .eq(Rider::getStatus, RiderCapacity.DISPATCHED)
                .set(Rider::getStatus, RiderCapacity.IDLE));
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
        List<RiderCapacityVO.Rider> rows = new ArrayList<>();
        for (Rider r : pool) {
            List<Order> orders = occupying.getOrDefault(r.getId(), List.of());
            inFlight += orders.size();
            if (RiderCapacity.IDLE.equals(r.getStatus())) {
                idle++;
            }
            RiderCapacityVO.Rider row = new RiderCapacityVO.Rider();
            row.setId(r.getId());
            row.setName(r.getName());
            row.setPhone(r.getPhone());
            row.setStatus(r.getStatus());
            row.setActiveOrders(orders.size());
            row.setLatitude(r.getLatitude());
            row.setLongitude(r.getLongitude());
            row.setLatestOrderNo(orders.isEmpty() ? null : orders.get(0).getOrderNo());
            rows.add(row);
        }
        vo.setIdle(idle);
        vo.setBusy(pool.size() - idle);
        vo.setInFlightOrders(inFlight);
        vo.setRiders(rows);
        vo.setNote("运力口径：一名骑手同一时刻只承载一单，下单即占用，完成收货/取消/全额退款后释放；"
                + "状态位与该骑手在途订单数不一致时按订单纠偏。");
        return vo;
    }

    @Override
    public RiderCapacityVO overviewByUser(Long userId) {
        return overview(resolveMerchantId(userId));
    }

    // ---------- 内部 ----------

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

    /** 按在途订单纠偏状态位（双向：漏释放的假忙、脏数据的假闲），并同步内存视图避免二次查询 */
    private void recoverStaleFlags(List<Rider> pool, Map<Long, List<Order>> occupying) {
        List<RiderCapacity.Load> loads = new ArrayList<>(pool.size());
        for (Rider r : pool) {
            loads.add(new RiderCapacity.Load(r.getId(), r.getStatus(),
                    occupying.getOrDefault(r.getId(), List.of()).size()));
        }
        for (RiderCapacity.Load l : RiderCapacity.driftedLoads(loads)) {
            String expected = RiderCapacity.expectedStatus(l.activeOrders());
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
