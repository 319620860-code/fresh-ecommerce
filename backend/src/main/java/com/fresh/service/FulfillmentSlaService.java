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

    /**
     * 品类履约时效承诺（P1-2 履约承诺分层，小时）：FRESH-叶菜鲜品 12h / COLD-冰鲜水果 24h / FROZEN-冻品 48h。
     * 超过承诺时效的「硬超时」触发补偿券（配送费退款在首次判定超时即触发，不受分层影响）。
     * 未知/缺失分级按 COLD=24h 兜底。
     */
    int promisedHours(String freshnessLevel);

    /** 承诺时效配置表（管理端展示与对账用）：{FRESH:12, COLD:24, FROZEN:48} */
    java.util.Map<String, Integer> promisedConfig();
}
