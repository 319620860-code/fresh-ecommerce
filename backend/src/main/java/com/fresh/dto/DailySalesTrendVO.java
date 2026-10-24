package com.fresh.dto;

import lombok.Data;

import java.time.LocalDate;

/**
 * 平台每日销售趋势（order 按日分组聚合）。
 */
@Data
public class DailySalesTrendVO {

    private LocalDate statDate;

    /** 当日有效订单数 */
    private Long orderCount;

    /** 当日销售额（元） */
    private java.math.BigDecimal salesAmount;
}
