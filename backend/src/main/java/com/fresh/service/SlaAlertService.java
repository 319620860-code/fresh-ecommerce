package com.fresh.service;

import com.fresh.dto.SlaAlertVO;

import java.util.List;

/**
 * SLA 超时告警：扫描在途超时订单生成告警，商家/平台查看与处理。
 */
public interface SlaAlertService {

    /** 扫描在途超时订单并生成告警（幂等：一单一条），返回新生成条数 */
    int scan();

    /** 商家视角：本店告警列表 */
    List<SlaAlertVO> merchantList(Long userId, String status);

    /** 平台视角：全平台告警列表 */
    List<SlaAlertVO> platformList(String status);

    /** 商家视角：待处理告警数 */
    int merchantPendingCount(Long userId);

    /** 处理告警（PENDING → HANDLED） */
    void handle(Long alertId);
}
