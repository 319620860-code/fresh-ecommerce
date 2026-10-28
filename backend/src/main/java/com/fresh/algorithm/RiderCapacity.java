package com.fresh.algorithm;

import java.util.ArrayList;
import java.util.List;

/**
 * 骑手运力占用判定（论文「不足与展望」4.4 调度引擎的运力约束部分）。
 *
 * <p>纯函数，不依赖 Spring/数据库，便于单测。派单是「一名骑手同一时刻只跑一单」的
 * 硬约束：先用「在途订单数」识别状态位与事实不一致的脏标记并回空闲，再在真正无在途
 * 单的骑手里就近取一人。</p>
 *
 * <p>在途口径为 {@link #isOccupying(String)}：下单（含未支付，预约即已占位）到送达之间
 * 占用运力；已完成、已取消（含超时关闭、全额退款）不再占用。</p>
 */
public final class RiderCapacity {

    /** 仍需要骑手履约的订单状态（占用运力） */
    public static final List<String> OCCUPYING_STATUSES = List.of("CREATED", "PAID", "SHIPPED", "DELIVERED");

    /** 空闲运力状态位 */
    public static final String IDLE = "IDLE";
    /** 已派单运力状态位 */
    public static final String DISPATCHED = "DISPATCHED";

    private RiderCapacity() {
    }

    /** 该订单状态是否占用骑手运力（null 安全，未知状态按不占用处理） */
    public static boolean isOccupying(String orderStatus) {
        return orderStatus != null && OCCUPYING_STATUSES.contains(orderStatus);
    }

    /**
     * 骑手状态位的应有值：有在途单即已派单，无在途单即空闲。
     * 状态位只是派单加速标记，事实以订单为准。
     */
    public static String expectedStatus(long activeOrders) {
        return activeOrders > 0 ? DISPATCHED : IDLE;
    }

    /**
     * 状态位与在途订单数不一致的骑手（两个方向都算漂移）：
     * 标记已派单却无在途单（漏释放，会造成运力假性流失）、
     * 标记空闲却有在途单（历史脏数据或未走派单入口的写入）。
     * 派单入口与运力看板都先按订单纠偏，因此不会出现运力永久流失。
     *
     * @param loads 每个骑手的 (状态位, 在途单数)
     * @return 需要改写状态位的骑手负载清单
     */
    public static List<Load> driftedLoads(List<Load> loads) {
        List<Load> drifted = new ArrayList<>();
        if (loads == null) {
            return drifted;
        }
        for (Load l : loads) {
            if (l != null && !expectedStatus(l.activeOrders()).equals(l.status())) {
                drifted.add(l);
            }
        }
        return drifted;
    }

    /**
     * 就近派单：只在「状态位空闲且确无在途单」的骑手里取最近者。
     * 距离相同取 id 较小者，保证同输入同输出（可复现，便于答辩演示与回归断言）。
     *
     * @return 选中的骑手 id；无可用运力返回 null
     */
    public static Long chooseNearestIdle(List<Candidate> candidates) {
        Long best = null;
        double bestDist = Double.MAX_VALUE;
        if (candidates == null) {
            return null;
        }
        for (Candidate c : candidates) {
            if (c == null || !IDLE.equals(c.status()) || c.activeOrders() > 0) {
                continue;
            }
            if (Double.isNaN(c.distanceKm()) || Double.isInfinite(c.distanceKm())) {
                continue;
            }
            if (c.distanceKm() < bestDist || (c.distanceKm() == bestDist && best != null && c.riderId() < best)) {
                bestDist = c.distanceKm();
                best = c.riderId();
            }
        }
        return best;
    }

    /** 骑手运力占用事实：状态位 + 在途订单数 */
    public record Load(long riderId, String status, long activeOrders) {
    }

    /** 派单候选：骑手 id + 状态位 + 在途单数 + 到收货地址的直线距离(km) */
    public record Candidate(long riderId, String status, long activeOrders, double distanceKm) {
    }
}
