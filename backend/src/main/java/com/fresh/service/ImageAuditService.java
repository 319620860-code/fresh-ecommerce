package com.fresh.service;

import com.fresh.dto.ImageAuditVO;

/**
 * 商品图视觉一致性巡检：尺寸、比例、文件体积、可读性。
 */
public interface ImageAuditService {

    /** 商家视角：本店商品图巡检 */
    ImageAuditVO merchantAudit(Long userId);

    /** 平台视角：全平台商品图巡检 */
    ImageAuditVO platformAudit();
}
