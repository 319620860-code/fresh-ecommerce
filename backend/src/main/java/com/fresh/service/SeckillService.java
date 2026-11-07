package com.fresh.service;

import com.fresh.dto.SeckillActivityVO;
import com.fresh.dto.SolarTermSeckillVO;

import java.util.List;

/**
 * 秒杀服务。
 */
public interface SeckillService {

    /** 秒杀活动列表（含商品信息、进度、倒计时；按开始时间倒序） */
    List<SeckillActivityVO> listActivities();

    /**
     * 节气秒杀专场（消费者端）：当前节气上下文 + 来源标记为 solar-term 的进行中/即将开始场次。
     *
     * <p>只认活动行的 {@code source} 字段，不用标题猜——标题商家可改。</p>
     */
    SolarTermSeckillVO solarTermPage();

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

    /**
     * 抢购（指定地址 + 设备标识）：设备标识用于 P1-D3 风控的「同设备当日次数」计数，
     * 由客户端上送，缺省时只校验用户维度。
     */
    com.fresh.dto.OrderVO kill(Long userId, Long activityId, Long addressId, String deviceId);
}
