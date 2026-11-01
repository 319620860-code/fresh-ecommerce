package com.fresh.service;

import com.fresh.dto.LogisticsTraceVO;

import java.util.List;

/**
 * 物流轨迹服务：发货、轨迹查询、运输进度模拟。
 */
public interface LogisticsService {

    /** 订单轨迹（按时间正序） */
    List<LogisticsTraceVO> listByOrderId(Long orderId);

    /**
     * 发货（商家/管理员）：PAID → SHIPPED，写入发货轨迹节点。
     */
    void ship(String orderNo, Long operatorUserId, String operatorRole);

    /**
     * 半小时达订单支付后自动拣货：PAID → SHIPPED，写入「拣货中」轨迹（无需商家手动发货）。
     */
    void autoPickup(Long orderId);

    /**
     * 模拟配送推进一步（商家/管理员，演示用）：按状态机补下一个轨迹节点，
     * 走到终节点时订单置为已送达（DELIVERED）。
     */
    void simulateNext(String orderNo, Long operatorUserId, String operatorRole);

    /** 骑手接单留痕（只写轨迹，不推进状态机；重复调用幂等） */
    void riderAccept(String orderNo, Long operatorUserId);

    /**
     * 开始拣货（商家/管理员）：PAID 订单进入分拣作业，写入「拣货中」轨迹节点。
     * 幂等：已在拣货中时抛业务异常提示。
     */
    void startPicking(String orderNo, Long operatorUserId, String operatorRole);

    /**
     * 拣货完成（商家/管理员）：写入「已打包」轨迹节点，等待配送员取货。
     * 前置：必须已开始拣货。
     */
    void pickingDone(String orderNo, Long operatorUserId, String operatorRole);
}
