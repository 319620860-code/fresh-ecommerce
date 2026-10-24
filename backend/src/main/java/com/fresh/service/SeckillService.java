package com.fresh.service;

import com.fresh.dto.SeckillActivityVO;

import java.util.List;

/**
 * 秒杀服务。
 */
public interface SeckillService {

    /** 秒杀活动列表（含商品信息、进度、倒计时；按开始时间倒序） */
    List<SeckillActivityVO> listActivities();

    /** 活动详情 */
    SeckillActivityVO detail(Long activityId);

    /**
     * 抢购：限购校验 → 扣减秒杀库存（乐观锁）→ 以秒杀价创建订单（默认收货地址）。
     *
     * @return 创建的订单（待支付，前端直接拉起支付弹窗）
     */
    com.fresh.dto.OrderVO kill(Long userId, Long activityId);

    /**
     * 抢购（指定收货地址）：适用于用户有多个地址、需要自选的场景。
     *
     * @param addressId 指定地址；为空时回落默认地址
     */
    com.fresh.dto.OrderVO kill(Long userId, Long activityId, Long addressId);
}
