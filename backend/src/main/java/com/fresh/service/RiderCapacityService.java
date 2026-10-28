package com.fresh.service;

import com.fresh.dto.RiderCapacityVO;
import com.fresh.entity.Rider;

/**
 * 骑手运力占用服务（论文「不足与展望」4.4 调度引擎的运力约束）。
 *
 * <p>运力事实以订单为准：一名骑手同时只承载一单，派单用 CAS 抢占空闲状态位，
 * 履约终态（完成/取消/全额退款）后回空闲；状态位与在途订单不一致时自动纠偏。</p>
 */
public interface RiderCapacityService {

    /**
     * 抢占一名运力：在本店「空闲且确无在途单」的骑手里取离收货地址最近者，
     * 并 CAS 置为已派单。无可用运力或并发抢占失败返回 null（下单不因此失败）。
     */
    Rider claim(Long merchantId, double lat, double lng);

    /** 释放运力：该骑手已无在途订单时置回空闲（幂等，riderId 为空直接跳过） */
    void release(Long riderId);

    /** 商家运力视图（按商家 id） */
    RiderCapacityVO overview(Long merchantId);

    /** 商家运力视图（按登录用户 id 解析本店商家） */
    RiderCapacityVO overviewByUser(Long userId);
}
