package com.fresh.dto;

import lombok.Data;

import java.util.List;

/**
 * 数据质量事件统计：管理端「数据质量」卡片一次取齐总量、待处理量与按 domain 分布。
 */
@Data
public class DataQualityEventStatsVO {

    /** 事件总数 */
    private long total;

    /** 待处理（OPEN）总数 */
    private long open;

    /** 待处理中的阻断级（BLOCK）数量 */
    private long blockOpen;

    /** 待处理中的警告级（WARN）数量 */
    private long warnOpen;

    /** 按 domain 的计数分布 */
    private List<DomainStat> domains;

    @Data
    public static class DomainStat {

        private String domain;

        private long total;

        private long open;
    }
}
