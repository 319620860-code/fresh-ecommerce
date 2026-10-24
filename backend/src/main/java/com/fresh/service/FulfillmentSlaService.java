package com.fresh.service;

import com.fresh.dto.SlaOverviewVO;

/**
 * 履约 SLA 服务：按「预计送达时间 vs 实际送达时间」统计按时率、迟到、在途超时、冷链按时率。
 */
public interface FulfillmentSlaService {

    /** 商家视角：本店近 30 天履约 SLA */
    SlaOverviewVO merchantSla(Long userId);

    /** 平台视角：全平台近 30 天履约 SLA */
    SlaOverviewVO platformSla();
}
