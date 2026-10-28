package com.fresh.service;

import com.fresh.dto.ImageAuditVO;

import java.util.List;

/**
 * 商品图视觉一致性巡检：尺寸、比例、文件体积、可读性。
 */
public interface ImageAuditService {

    /** 商家视角：本店商品图巡检 */
    ImageAuditVO merchantAudit(Long userId);

    /** 平台视角：全平台商品图巡检 */
    ImageAuditVO platformAudit();

    /**
     * 平台向不合规商品所属商家下发整改提醒（bizNo 幂等：同一商品已提醒过则跳过）。
     *
     * @param productIds 指定商品；null/空 = 全部不合规商品
     */
    ImageAuditVO.NotifyResult notifyIssues(List<Long> productIds);
}
