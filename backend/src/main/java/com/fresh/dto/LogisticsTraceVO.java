package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 物流轨迹节点 VO。
 */
@Data
public class LogisticsTraceVO {

    private Long id;

    /** 节点：已发货/运输中/派送中/已签收 */
    private String node;

    private String description;

    private String location;

    /** 冷链温度（℃） */
    private BigDecimal coldTemp;

    private LocalDateTime traceTime;
}
