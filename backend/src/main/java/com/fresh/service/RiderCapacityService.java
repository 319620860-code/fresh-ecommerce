package com.fresh.service;

import com.fresh.algorithm.RiderCapacity;
import com.fresh.dto.RiderCapacityVO;
import com.fresh.entity.Rider;

/**
 * 骑手运力占用服务（论文「不足与展望」4.4 调度引擎）。
 *
 * <p>运力事实以订单为准：骑手按「并单容量」承载多单，派单在锁内复核余量后占位，
 * 履约终态（完成/取消/全额退款）后释放；状态位与在途订单不一致时自动纠偏。</p>
 */
public interface RiderCapacityService {

    /**
     * 抢占一名运力：按「在线 + 有并单余量 + 服务半径内 + 赶得上承诺时间」筛候选，
     * 取最近者并在行锁内复核余量后占位。
     *
     * @param etaMinutes     本单从取货到送达的预计耗时（用于时效可行性判定）
     * @param promiseMinutes 距承诺送达的剩余分钟，≤0 表示不设时效约束
     * @return 派单结果：命中骑手 + 原因（未命中时 rider 为 null，下单不因此失败）
     */
    ClaimOutcome claim(Long merchantId, double lat, double lng, int etaMinutes, int promiseMinutes);

    /** 无时效约束的派单入口（秒杀/预售等旁路沿用） */
    default ClaimOutcome claim(Long merchantId, double lat, double lng) {
        return claim(merchantId, lat, lng, 0, 0);
    }

    /** 释放运力：该骑手已无在途订单时置回可派（幂等，riderId 为空直接跳过） */
    void release(Long riderId);

    /** 商家运力视图（按商家 id） */
    RiderCapacityVO overview(Long merchantId);

    /** 商家运力视图（按登录用户 id 解析本店商家） */
    RiderCapacityVO overviewByUser(Long userId);

    /** 派单结果：命中的骑手（可为 null）+ 未命中原因与人话说明 */
    record ClaimOutcome(Rider rider, RiderCapacity.Reason reason, String detail) {

        public static ClaimOutcome none(RiderCapacity.Reason reason, String detail) {
            return new ClaimOutcome(null, reason, detail);
        }

        public boolean assigned() {
            return rider != null;
        }
    }
}
