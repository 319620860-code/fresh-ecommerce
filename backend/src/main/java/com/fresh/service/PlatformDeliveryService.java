package com.fresh.service;

import com.fresh.entity.Order;

/**
 * 平台运力对接服务（市场化运力，mock 达达开放平台）。
 *
 * <p>设计口径：鲜达不自建骑手端——市场有成熟的骑手 App（达达/蜂鸟/顺丰同城），
 * 商家把配送外包给平台运力，本服务负责：</p>
 * <ul>
 *   <li><b>发单</b>：下单后向平台创建运单（mock 秒接单，返回骑手信息）；</li>
 *   <li><b>状态流转</b>：平台骑手到店取货 → 订单 PAID→SHIPPED（与商家发货同一状态机，
 *       后续物流轨迹交给 {@code LogisticsService.autoProgress} 既有任务推进）；</li>
 *   <li><b>降级兜底</b>：平台不可用时抛 {@link PlatformDeliveryException}，
 *       由下单链路捕获后降级走自有运力调度引擎（RiderCapacity，论文 4.4）。</li>
 * </ul>
 *
 * <p>换接真实平台只需替换本实现（达达开放平台 / 美团配送开放平台的
 * createByOrder + 状态回调各映射到这里两个方法），上层业务不动。</p>
 */
public interface PlatformDeliveryService {

    /**
     * 平台发单：写发单流水（DISPATCHED，mock 秒接单）并回写订单平台单号/骑手快照。
     *
     * @throws com.fresh.service.PlatformDeliveryService.PlatformDeliveryException 平台不可用（触发降级自有运力）
     */
    void dispatch(Order order);

    /**
     * 流转一轮：DISPATCHED 且已到取货时间的单模拟平台骑手取货（CAS PAID→SHIPPED + 轨迹 + 站内信）；
     * PICKED_UP 且订单已 DELIVERED 的回写流水 DELIVERED。
     *
     * @return 本轮推进的运单数
     */
    int advance();

    /** 平台运力不可用（触发自有运力降级兜底） */
    class PlatformDeliveryException extends RuntimeException {
        public PlatformDeliveryException(String message) {
            super(message);
        }
    }
}
