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

    /**
     * 平台视角：处理任意告警（闭环，对齐平台介入工单）。
     *
     * @param action URGE-责令商家限时处理（PENDING → URGED）；
     *               COMPENSATE-平台主动赔付（幂等赔付链路，→ HANDLED）；
     *               CLOSE-关闭告警（误报/已恢复，→ HANDLED）
     * @return 处理结果摘要（供前端成功提示展示，如赔付了什么）
     */
    String handle(Long alertId, String action, String remark, Long adminUserId);

    /** 商家视角：处理本店告警（PENDING → HANDLED），非本店告警一律按「不存在」拒绝 */
    void handleForMerchant(Long alertId, Long userId);
}
