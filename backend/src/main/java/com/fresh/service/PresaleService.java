package com.fresh.service;

import com.fresh.dto.OrderVO;
import com.fresh.dto.PresaleActivityVO;

import java.util.List;

/**
 * 预售服务（产地预售：预售价下单，订单带预计发货时间）。
 */
public interface PresaleService {

    /** 预售活动列表 */
    List<PresaleActivityVO> listActivities();

    /** 活动详情 */
    PresaleActivityVO detail(Long activityId);

    /** 预约/抢购：限购校验 → 扣预售库存 → 预售价下单（默认收货地址） */
    OrderVO reserve(Long userId, Long activityId);

    /** 预约/抢购（指定收货地址）：适用于用户有多个地址、需要自选的场景 */
    OrderVO reserve(Long userId, Long activityId, Long addressId);
}
