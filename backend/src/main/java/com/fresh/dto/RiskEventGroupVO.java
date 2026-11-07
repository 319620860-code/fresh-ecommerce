package com.fresh.dto;

import lombok.Data;

/**
 * 风控事件分组计数（按场景 / 规则 / 决策）。
 */
@Data
public class RiskEventGroupVO {

    /** 分组键（场景名、规则编码或决策值） */
    private String key;

    private long count;
}
