package com.fresh.dto;

import com.fresh.entity.CompetitorCityReconcile;
import lombok.Data;

import java.util.List;

/**
 * 竞品批次详情：批次头 + 城市×业态对账行。
 */
@Data
public class CompetitorBatchDetailVO {

    private CompetitorBatchVO batch;

    private List<CompetitorCityReconcile> cityReconcile;
}
