package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 商家销售趋势（供 ECharts 折线图使用）。
 */
@Data
public class SalesTrendVO {

    /** 日期列表，如 ["10-07","10-08",...] */
    private List<String> dates;

    /** 每日订单数 */
    private List<Long> orderCounts;

    /** 每日销售额 */
    private List<BigDecimal> salesAmounts;
}
