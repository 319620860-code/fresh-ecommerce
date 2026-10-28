package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.fresh.algorithm.RiderCapacity.Candidate;
import static com.fresh.algorithm.RiderCapacity.Load;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 骑手运力占用判定单测（纯函数，无需 Spring/数据库）。
 */
class RiderCapacityTest {

    private static Candidate idle(long id, double distanceKm) {
        return new Candidate(id, RiderCapacity.IDLE, 0, distanceKm);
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
    @DisplayName("就近派单：空闲骑手里取离收货地址最近者")
    void choosesNearestIdle() {
        Long picked = RiderCapacity.chooseNearestIdle(List.of(
                idle(1, 3.4), idle(2, 0.8), idle(3, 1.2)));
        assertEquals(2L, picked.longValue());
    }

    @Test
    @DisplayName("已派单或有在途单的骑手不参与派单")
    void skipsBusyRiders() {
        Long picked = RiderCapacity.chooseNearestIdle(List.of(
                new Candidate(1, RiderCapacity.DISPATCHED, 1, 0.1),
                new Candidate(2, RiderCapacity.IDLE, 1, 0.2),
                idle(3, 2.5)));
        assertEquals(3L, picked.longValue());
    }

    @Test
    @DisplayName("满载返回 null（下单不因此失败，只是不挂骑手）")
    void returnsNullWhenSaturated() {
        assertNull(RiderCapacity.chooseNearestIdle(List.of(
                new Candidate(1, RiderCapacity.DISPATCHED, 2, 0.1),
                new Candidate(2, RiderCapacity.IDLE, 1, 0.2))));
        assertNull(RiderCapacity.chooseNearestIdle(List.of()));
        assertNull(RiderCapacity.chooseNearestIdle(null));
    }

    @Test
    @DisplayName("距离相同取 id 较小者，与候选顺序无关（结果可复现）")
    void tieBreakIsDeterministic() {
        List<Candidate> a = List.of(idle(1, 2.0), idle(2, 2.0), idle(3, 2.0));
        List<Candidate> b = List.of(idle(3, 2.0), idle(2, 2.0), idle(1, 2.0));
        assertEquals(1L, RiderCapacity.chooseNearestIdle(a).longValue());
        assertEquals(1L, RiderCapacity.chooseNearestIdle(b).longValue());
    }

    @Test
    @DisplayName("坐标缺失（距离为 NaN）的骑手不参与派单")
    void skipsUnknownLocation() {
        Long picked = RiderCapacity.chooseNearestIdle(List.of(
                idle(1, Double.NaN), idle(2, 5.0)));
        assertEquals(2L, picked.longValue());
        assertNull(RiderCapacity.chooseNearestIdle(List.of(idle(1, Double.NaN))));
    }

    @Test
    @DisplayName("状态位漂移识别：两个方向都按在途订单纠偏")
    void detectsFlagDriftBothWays() {
        assertEquals(RiderCapacity.IDLE, RiderCapacity.expectedStatus(0));
        assertEquals(RiderCapacity.DISPATCHED, RiderCapacity.expectedStatus(1));

        List<Load> loads = List.of(
                new Load(1, RiderCapacity.DISPATCHED, 0),   // 假忙：漏释放，需回空闲
                new Load(2, RiderCapacity.DISPATCHED, 2),   // 正常占用
                new Load(3, RiderCapacity.IDLE, 0),         // 正常空闲
                new Load(4, RiderCapacity.IDLE, 3));        // 假闲：历史脏数据，需置已派单
        List<Load> drifted = RiderCapacity.driftedLoads(loads);
        assertEquals(2, drifted.size());
        assertEquals(1L, drifted.get(0).riderId());
        assertEquals(4L, drifted.get(1).riderId());
        assertEquals(List.of(), RiderCapacity.driftedLoads(List.of()));
    }
}
