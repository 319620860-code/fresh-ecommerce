package com.fresh.algorithm;

import java.util.ArrayList;
import java.util.List;

/**
 * 骑手运力与派单判定（论文「不足与展望」4.4 调度引擎）。
 *
 * <p>纯函数，不依赖 Spring/数据库，便于单测。四条硬门槛 + 一条就近排序：
 * 在线（非 OFFLINE）→ 有并单余量（在途单 &lt; max_load）→ 收货地址在骑手服务半径内
 * → 承诺时间内送得达（ETA + 并单附加耗时 ≤ 承诺剩余分钟），满足者里取距离最近、
 * id 最小者，保证同输入同输出（可复现，便于答辩演示与回归断言）。</p>
 *
 * <p>在途口径为 {@link #isOccupying(String)}：下单（含未支付，预约即已占位）到送达之间
 * 占用运力；已完成、已取消（含超时关闭、全额退款）不再占用。</p>
 *
 * <p>对照行业做法：即时配送靠「并单」而非「一人一单」支撑 30 分钟达的成本模型
 * （{@link #DEFAULT_MAX_LOAD} 即每趟可承载的单量），并把超时风险作为派单约束而非事后补救。</p>
 */
public final class RiderCapacity {

    /** 仍需要骑手履约的订单状态（占用运力） */
    public static final List<String> OCCUPYING_STATUSES = List.of("CREATED", "PAID", "SHIPPED", "DELIVERED");

    /** 在线可派（仍有并单余量） */
    public static final String IDLE = "IDLE";
    /** 占用中（已派单；在并单口径下表示已满载） */
    public static final String DISPATCHED = "DISPATCHED";
    /** 骑手端自报的未上线状态：不参与派单，但名下在途单仍占运力 */
    public static final String OFFLINE = "OFFLINE";

    /** 默认并单容量：一名骑手同一时刻最多承载 3 单 */
    public static final int DEFAULT_MAX_LOAD = 3;
    /** 默认服务半径(km)：与盒马「3 公里 30 分钟」口径一致 */
    public static final double DEFAULT_RADIUS_KM = 3.0;
    /** 并单时第 2 单起每单追加的绕行耗时（分钟）：用于判定「还送不送得达」 */
    public static final int SHARE_PENALTY_MINUTES = 4;

    private RiderCapacity() {
    }

    /** 该订单状态是否占用骑手运力（null 安全，未知状态按不占用处理） */
    public static boolean isOccupying(String orderStatus) {
        return orderStatus != null && OCCUPYING_STATUSES.contains(orderStatus);
    }

    /** 归一化并单容量：null/非正数按默认值，避免脏数据把运力池清零 */
    public static int normalizeMaxLoad(Integer maxLoad) {
        return maxLoad == null || maxLoad < 1 ? DEFAULT_MAX_LOAD : maxLoad;
    }

    /** 归一化服务半径：null/非正数按默认值 */
    public static double normalizeRadiusKm(java.math.BigDecimal radiusKm) {
        return radiusKm == null || radiusKm.doubleValue() <= 0 ? DEFAULT_RADIUS_KM : radiusKm.doubleValue();
    }

    /** 归一化服务半径（double 版，供派单候选直接使用） */
    public static double normalizeRadiusKm(double radiusKm) {
        return radiusKm <= 0 || Double.isNaN(radiusKm) ? DEFAULT_RADIUS_KM : radiusKm;
    }

    /** 是否还有并单余量 */
    public static boolean hasHeadroom(long activeOrders, int maxLoad) {
        return activeOrders < normalizeMaxLoad(maxLoad);
    }

    /**
     * 状态位的应有值：满载即已派单，未满即在线可派。
     * 状态位只是派单加速标记，事实以订单为准；OFFLINE 由骑手端掌控，不由本函数推导。
     */
    public static String expectedStatus(long activeOrders, int maxLoad) {
        return hasHeadroom(activeOrders, maxLoad) ? IDLE : DISPATCHED;
    }

    /** 一人一单口径下的应有状态（保留给历史断言与降级路径） */
    public static String expectedStatus(long activeOrders) {
        return activeOrders > 0 ? DISPATCHED : IDLE;
    }

    /**
     * 状态位与在途订单数不一致的骑手（两个方向都算漂移）：
     * 标记满载却仍有余量（运力假性流失）、标记可派却已满载（漏占位）。
     * OFFLINE 跳过——那是骑手自报状态，不能被订单事实覆盖。
     */
    public static List<Load> driftedLoads(List<Load> loads) {
        List<Load> drifted = new ArrayList<>();
        if (loads == null) {
            return drifted;
        }
        for (Load l : loads) {
            if (l == null || OFFLINE.equals(l.status())) {
                continue;
            }
            if (!expectedStatus(l.activeOrders(), l.maxLoad()).equals(l.status())) {
                drifted.add(l);
            }
        }
        return drifted;
    }

    /**
     * 派单：先取「赶得上承诺时间」的最近骑手；若半径内只剩赶不上的骑手，
     * 仍按风险最小派单（ASSIGNED_AT_RISK）而不是不派——不派等于这单没人送，比轻微超时更糟。
     * 真正不派的只有「无在线运力 / 全部满载 / 超服务半径 / 缺坐标」四种硬约束。
     */
    public static Choice chooseBest(List<Candidate> candidates) {
        List<Candidate> feasible = rankEligible(candidates);
        if (!feasible.isEmpty()) {
            Candidate best = feasible.get(0);
            return new Choice(best.riderId(), Reason.ASSIGNED,
                    String.format("就近命中，距离 %.2f km", best.distanceKm()));
        }
        List<Candidate> atRisk = rankAtRisk(candidates);
        if (!atRisk.isEmpty()) {
            Candidate best = atRisk.get(0);
            return new Choice(best.riderId(), Reason.ASSIGNED_AT_RISK, String.format(
                    "超时风险派单：距离 %.2f km，预计超承诺 %d 分钟", best.distanceKm(), riskMinutes(best)));
        }
        return rejection(candidates);
    }

    /** 通过硬门槛但赶不上承诺时间的候选：按超时风险升序、距离升序、id 升序 */
    public static List<Candidate> rankAtRisk(List<Candidate> candidates) {
        List<Candidate> out = passHardGates(candidates);
        out.removeIf(RiderCapacity::canMeetPromise);
        out.sort((a, b) -> riskMinutes(a) != riskMinutes(b)
                ? Integer.compare(riskMinutes(a), riskMinutes(b))
                : (a.distanceKm() == b.distanceKm()
                        ? Long.compare(a.riderId(), b.riderId())
                        : Double.compare(a.distanceKm(), b.distanceKm())));
        return out;
    }

    /** 预计超承诺分钟数（≤0 表示仍赶得上） */
    public static int riskMinutes(Candidate c) {
        if (c.promiseMinutes() <= 0) {
            return 0;
        }
        return (int) Math.ceil(c.etaMinutes()
                + (double) Math.max(0, c.activeOrders()) * SHARE_PENALTY_MINUTES) - c.promiseMinutes();
    }

    /** 硬门槛：在线 + 有并单余量 + 有坐标 + 在服务半径内（时效不在此判定） */
    private static List<Candidate> passHardGates(List<Candidate> candidates) {
        List<Candidate> out = new ArrayList<>();
        if (candidates == null) {
            return out;
        }
        for (Candidate c : candidates) {
            if (c == null || OFFLINE.equals(c.status()) || !hasHeadroom(c.activeOrders(), c.maxLoad())) {
                continue;
            }
            if (Double.isNaN(c.distanceKm()) || Double.isInfinite(c.distanceKm())) {
                continue;
            }
            if (c.distanceKm() > normalizeRadiusKm(c.radiusKm())) {
                continue;
            }
            out.add(c);
        }
        return out;
    }

    /**
     * 可派候选排序表（并发派单时上层按此顺序逐个在行锁内复核余量）：
     * 在线 → 有并单余量 → 有坐标 → 在服务半径内 → 赶得上承诺时间，再按距离升序、id 升序。
     */
    public static List<Candidate> rankEligible(List<Candidate> candidates) {
        List<Candidate> out = passHardGates(candidates);
        out.removeIf(c -> !canMeetPromise(c));
        out.sort((a, b) -> a.distanceKm() == b.distanceKm()
                ? Long.compare(a.riderId(), b.riderId())
                : Double.compare(a.distanceKm(), b.distanceKm()));
        return out;
    }

    /** 无可派候选时给出具体原因（供日志与运力页解释） */
    private static Choice rejection(List<Candidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return new Choice(null, Reason.NO_RIDER_POOL, "本店暂无骑手运力记录");
        }
        int online = 0;
        int headroom = 0;
        int located = 0;
        int inRadius = 0;
        double nearest = Double.MAX_VALUE;
        for (Candidate c : candidates) {
            if (c == null) {
                continue;
            }
            if (OFFLINE.equals(c.status())) {
                continue;
            }
            online++;
            if (!hasHeadroom(c.activeOrders(), c.maxLoad())) {
                continue;
            }
            headroom++;
            if (Double.isNaN(c.distanceKm()) || Double.isInfinite(c.distanceKm())) {
                continue;
            }
            located++;
            nearest = Math.min(nearest, c.distanceKm());
            if (c.distanceKm() > normalizeRadiusKm(c.radiusKm())) {
                continue;
            }
            inRadius++;
        }
        if (online == 0) {
            return new Choice(null, Reason.ALL_OFFLINE, "全部 " + candidates.size() + " 名骑手未上线");
        }
        if (headroom == 0) {
            return new Choice(null, Reason.ALL_FULL,
                    online + " 名在线骑手已满载（在途单已达并单上限）");
        }
        if (located == 0) {
            return new Choice(null, Reason.NO_COORDINATE, headroom + " 名可派骑手缺少坐标，无法就近匹配");
        }
        if (inRadius == 0) {
            return new Choice(null, Reason.OUT_OF_RADIUS, String.format(
                    "收货地址距最近可派骑手约 %.1f km，超出全部骑手服务半径", nearest));
        }
        // 走到这里说明半径内确有骑手却拿不出候选：只可能是并发派单在行锁复核时已被占满
        return new Choice(null, Reason.ALL_FULL, String.format(
                "半径内 %d 名骑手的运力已在并发复核中被占满", inRadius));
    }

    /** 该候选在当前负载下是否还赶得上承诺时间（promiseMinutes ≤ 0 表示无承诺时间约束） */
    public static boolean canMeetPromise(Candidate c) {
        if (c.promiseMinutes() <= 0) {
            return true;
        }
        int minutes = (int) Math.ceil(c.etaMinutes()
                + (double) Math.max(0, c.activeOrders()) * SHARE_PENALTY_MINUTES);
        return minutes <= c.promiseMinutes();
    }

    /** 派单未命中原因（供日志与运力页解释「为什么没挂骑手」） */
    public enum Reason {
        /** 命中并派单（赶得上承诺时间） */
        ASSIGNED,
        /** 半径内只剩赶不上承诺时间的骑手：按超时风险最小派单，而非不派 */
        ASSIGNED_AT_RISK,
        /** 本店无骑手记录 */
        NO_RIDER_POOL,
        /** 骑手全部未上线 */
        ALL_OFFLINE,
        /** 在线骑手全部满载（或候选在行锁复核后已被占满） */
        ALL_FULL,
        /** 可派骑手缺坐标 */
        NO_COORDINATE,
        /** 收货地址超出全部可派骑手服务半径 */
        OUT_OF_RADIUS;

        /**
         * 是否属于「运力恢复后可能派成功」的可恢复原因。
         * 可恢复（离线 / 满载 / 缺坐标）继续交给每分钟的自动补派任务重试；
         * 结构性（超服务半径、本店无骑手）重试同一套硬门槛永远失败，
         * 必须改走降级（转平台运力）或关单退款终态，否则已支付单会永久挂在待发货。
         */
        public boolean recoverable() {
            return switch (this) {
                case ALL_OFFLINE, ALL_FULL, NO_COORDINATE -> true;
                case NO_RIDER_POOL, OUT_OF_RADIUS -> false;
                default -> false;
            };
        }
    }

    /** 派单结果：命中的骑手 id（可为 null）+ 原因 + 人话说明 */
    public record Choice(Long riderId, Reason reason, String detail) {
        public boolean assigned() {
            return riderId != null && (reason == Reason.ASSIGNED || reason == Reason.ASSIGNED_AT_RISK);
        }
    }

    /** 骑手运力占用事实：状态位 + 在途订单数 + 并单上限 */
    public record Load(long riderId, String status, long activeOrders, int maxLoad) {
    }

    /**
     * 派单候选。
     *
     * @param distanceKm    骑手到收货地址的直线距离（无坐标传 NaN）
     * @param radiusKm      该骑手服务半径
     * @param etaMinutes    该单从取货到送达的预计耗时
     * @param promiseMinutes 距承诺送达的剩余分钟（≤0 表示不设时效约束）
     */
    public record Candidate(long riderId, String status, long activeOrders, int maxLoad,
                            double distanceKm, double radiusKm, int etaMinutes, int promiseMinutes) {
    }
}
