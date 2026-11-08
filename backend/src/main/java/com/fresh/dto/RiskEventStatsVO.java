package com.fresh.dto;

import lombok.Data;

import java.util.List;

/**
 * 风控事件统计结果：总量、决策分布，以及按场景 / 规则的分组。
 */
@Data
public class RiskEventStatsVO {

    private long total;

    private long passCount;

    private long rejectCount;

    private long reviewCount;

    /** REVIEW 决策中尚未复核的数量（“待复核数”以此为准） */
    private long pendingReviewCount;

    /** 已完成人工复核的数量（含已复核的非 REVIEW 历史数据） */
    private long reviewedCount;

    private List<RiskEventGroupVO> byScene;

    private List<RiskEventGroupVO> byRule;

    private List<RiskEventGroupVO> byDecision;
}
