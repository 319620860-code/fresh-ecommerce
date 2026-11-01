package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.fresh.algorithm.RiderCapacity.Candidate;
import static com.fresh.algorithm.RiderCapacity.Load;
import static com.fresh.algorithm.RiderCapacity.Reason;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 骑手运力与派单判定单测（纯函数，无需 Spring/数据库）。
 */
class RiderCapacityTest {

    /** 无时效约束（promiseMinutes=0）、半径 3km 的常规候选 */
    private static Candidate cand(long id, String status, long active, int maxLoad, double distanceKm) {
        return new Candidate(id, status, active, maxLoad, distanceKm, 3.0, 10, 0);
    }

    private static Candidate idle(long id, double distanceKm) {
        return cand(id, RiderCapacity.IDLE, 0, 3, distanceKm);
    }

    @Test
    @DisplayName("在途口径：下单到送达占用运力，完成/取消不占用")
    void occupyingStatuses() {
        assertTrue(RiderCapacity.isOccupying("CREATED"));
        assertTrue(RiderCapacity.isOccupying("PAID"));
        assertTrue(RiderCapacity.isOccupying("SHIPPED"));
        assertTrue(RiderCapacity.isOccupying("DELIVERED"));
        assertFalse(RiderCapacity.isOccupying("COMPLETED"));
        assertFalse(RiderCapacity.isOccupying("CANCELLED"));
        assertFalse(RiderCapacity.isOccupying(null));
    }

    @Test
    @DisplayName("就近派单：可派骑手里取离收货地址最近者")
    void choosesNearestEligible() {
        RiderCapacity.Choice picked = RiderCapacity.chooseBest(List.of(
                idle(1, 3.4), idle(2, 0.8), idle(3, 1.2)));
        assertTrue(picked.assigned());
        assertEquals(2L, picked.riderId().longValue());
        assertEquals(Reason.ASSIGNED, picked.reason());
    }

    @Test
    @DisplayName("并单容量：未达上限的骑手仍可继续派单（不再是一人一单）")
    void allowsSharedLoad() {
        RiderCapacity.Choice picked = RiderCapacity.chooseBest(List.of(
                cand(1, RiderCapacity.IDLE, 1, 3, 0.5),
                cand(2, RiderCapacity.IDLE, 2, 3, 0.9)));
        assertEquals(1L, picked.riderId().longValue());
        assertEquals(Reason.ASSIGNED, picked.reason());
    }

    @Test
    @DisplayName("满载判定：在途单已达上限的骑手不参与派单，全满载给出 ALL_FULL 原因")
    void skipsFullRidersAndReportsReason() {
        RiderCapacity.Choice picked = RiderCapacity.chooseBest(List.of(
                cand(1, RiderCapacity.DISPATCHED, 3, 3, 0.1),
                cand(2, RiderCapacity.IDLE, 3, 3, 0.2),
                idle(3, 2.5)));
        assertEquals(3L, picked.riderId().longValue());

        RiderCapacity.Choice full = RiderCapacity.chooseBest(List.of(
                cand(1, RiderCapacity.DISPATCHED, 3, 3, 0.1),
                cand(2, RiderCapacity.IDLE, 5, 3, 0.2)));
        assertNull(full.riderId());
        assertEquals(Reason.ALL_FULL, full.reason());
        assertTrue(full.detail().contains("满载"));
    }

    @Test
    @DisplayName("未上线骑手不参与派单，但名下在途单仍占运力")
    void offlineRidersAreNotDispatchable() {
        RiderCapacity.Choice only = RiderCapacity.chooseBest(List.of(
                cand(1, RiderCapacity.OFFLINE, 0, 3, 0.1),
                idle(2, 1.5)));
        assertEquals(2L, only.riderId().longValue());

        RiderCapacity.Choice allOffline = RiderCapacity.chooseBest(List.of(
                cand(1, RiderCapacity.OFFLINE, 2, 3, 0.1),
                cand(2, RiderCapacity.OFFLINE, 0, 3, 0.2)));
        assertEquals(Reason.ALL_OFFLINE, allOffline.reason());
    }

    @Test
    @DisplayName("服务半径：超出半径的候选被排除，全部超圈给出 OUT_OF_RADIUS 与最近距离")
    void enforcesServiceRadius() {
        RiderCapacity.Choice far = RiderCapacity.chooseBest(List.of(
                new Candidate(1, RiderCapacity.IDLE, 0, 3, 4.2, 3.0, 10, 0),
                new Candidate(2, RiderCapacity.IDLE, 0, 3, 2.1, 3.0, 10, 0)));
        assertEquals(2L, far.riderId().longValue());

        RiderCapacity.Choice allFar = RiderCapacity.chooseBest(List.of(
                new Candidate(1, RiderCapacity.IDLE, 0, 3, 4.2, 3.0, 10, 0),
                new Candidate(2, RiderCapacity.IDLE, 0, 3, 6.0, 3.0, 10, 0)));
        assertEquals(Reason.OUT_OF_RADIUS, allFar.reason());
        assertTrue(allFar.detail().contains("4.2"));
    }

    @Test
    @DisplayName("时效可行性：优先派赶得上的骑手；只剩赶不上的则按风险最小兜底派单而非不派")
    void enforcesPromiseWindow() {
        // 半小时达承诺 30 分钟：空载 ETA 26 可行；已背 2 单的骑手 26+8=34 超窗
        RiderCapacity.Choice picked = RiderCapacity.chooseBest(List.of(
                new Candidate(1, RiderCapacity.IDLE, 2, 3, 0.4, 3.0, 26, 30),
                new Candidate(2, RiderCapacity.IDLE, 0, 3, 1.8, 3.0, 26, 30)));
        assertEquals(2L, picked.riderId().longValue());
        assertEquals(Reason.ASSIGNED, picked.reason());

        // 只剩超窗骑手（26+8=34 与 28+4=32 都超过 30 分钟承诺）：仍派单，取风险最小者
        RiderCapacity.Choice risky = RiderCapacity.chooseBest(List.of(
                new Candidate(1, RiderCapacity.IDLE, 2, 3, 0.4, 3.0, 26, 30),
                new Candidate(2, RiderCapacity.IDLE, 1, 3, 2.2, 3.0, 28, 30)));
        assertEquals(2L, risky.riderId().longValue());
        assertEquals(Reason.ASSIGNED_AT_RISK, risky.reason());
        assertTrue(risky.assigned());
        // 风险分钟：ETA 26 + 1 单并单附加 4 = 30，恰好不超承诺
        assertEquals(0, RiderCapacity.riskMinutes(
                new Candidate(2, RiderCapacity.IDLE, 1, 3, 2.2, 3.0, 26, 30)));
        assertEquals(4, RiderCapacity.riskMinutes(
                new Candidate(1, RiderCapacity.IDLE, 2, 3, 0.4, 3.0, 26, 30)));
    }

    @Test
    @DisplayName("满载返回空结果（下单不因此失败，只是不挂骑手）")
    void returnsEmptyWhenNoPool() {
        assertNull(RiderCapacity.chooseBest(List.of()).riderId());
        assertEquals(Reason.NO_RIDER_POOL, RiderCapacity.chooseBest(List.of()).reason());
        assertEquals(Reason.NO_RIDER_POOL, RiderCapacity.chooseBest(null).reason());
    }

    @Test
    @DisplayName("距离相同取 id 较小者，与候选顺序无关（结果可复现）")
    void tieBreakIsDeterministic() {
        List<Candidate> a = List.of(idle(1, 2.0), idle(2, 2.0), idle(3, 2.0));
        List<Candidate> b = List.of(idle(3, 2.0), idle(2, 2.0), idle(1, 2.0));
        assertEquals(1L, RiderCapacity.chooseBest(a).riderId().longValue());
        assertEquals(1L, RiderCapacity.chooseBest(b).riderId().longValue());
        // 排序表同样稳定：供并发派单按序逐个加锁复核
        assertEquals(List.of(1L, 2L, 3L), RiderCapacity.rankEligible(b).stream()
                .map(Candidate::riderId).toList());
    }

    @Test
    @DisplayName("坐标缺失（距离为 NaN）的骑手不参与派单，全缺坐标给出对应原因")
    void skipsUnknownLocation() {
        assertEquals(2L, RiderCapacity.chooseBest(List.of(
                idle(1, Double.NaN), idle(2, 2.5))).riderId().longValue());
        assertEquals(Reason.NO_COORDINATE,
                RiderCapacity.chooseBest(List.of(idle(1, Double.NaN))).reason());
    }

    @Test
    @DisplayName("脏数据归一化：容量/半径缺失或非法回落到默认档")
    void normalizesDirtyConfig() {
        assertEquals(3, RiderCapacity.normalizeMaxLoad(null));
        assertEquals(3, RiderCapacity.normalizeMaxLoad(0));
        assertEquals(1, RiderCapacity.normalizeMaxLoad(1));
        assertEquals(3.0, RiderCapacity.normalizeRadiusKm(0.0));
        assertEquals(5.0, RiderCapacity.normalizeRadiusKm(5.0));
        // 容量为 0 的脏数据不应把运力池清零
        assertEquals(1L, RiderCapacity.chooseBest(List.of(
                new Candidate(1, RiderCapacity.IDLE, 0, 0, 1.0, 0.0, 10, 0))).riderId().longValue());
    }

    @Test
    @DisplayName("状态位漂移识别：两个方向都按在途订单纠偏，OFFLINE 不被覆盖")
    void detectsFlagDriftBothWays() {
        assertEquals(RiderCapacity.IDLE, RiderCapacity.expectedStatus(0));
        assertEquals(RiderCapacity.DISPATCHED, RiderCapacity.expectedStatus(1));
        assertEquals(RiderCapacity.IDLE, RiderCapacity.expectedStatus(2, 3));
        assertEquals(RiderCapacity.DISPATCHED, RiderCapacity.expectedStatus(3, 3));

        List<Load> loads = List.of(
                new Load(1, RiderCapacity.DISPATCHED, 0, 3),   // 假忙：漏释放，需回可派
                new Load(2, RiderCapacity.DISPATCHED, 3, 3),   // 正常满载
                new Load(3, RiderCapacity.IDLE, 0, 3),         // 正常可派
                new Load(4, RiderCapacity.IDLE, 3, 3),         // 假闲：历史脏数据，需置满载
                new Load(5, RiderCapacity.OFFLINE, 0, 3));     // 骑手自报未上线，不纠偏
        List<Load> drifted = RiderCapacity.driftedLoads(loads);
        assertEquals(2, drifted.size());
        assertEquals(1L, drifted.get(0).riderId());
        assertEquals(4L, drifted.get(1).riderId());
        assertEquals(List.of(), RiderCapacity.driftedLoads(List.of()));
    }
}
