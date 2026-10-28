package com.fresh.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 商品温控采样点（C 端温度曲线 + 结算前置校验） */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class TemperaturePointVO {

    private Long id;

    private String zone;

    private BigDecimal temp;

    /** OK / WARN */
    private String status;

    private LocalDateTime recordedAt;

    /** 所属温区合规下限（℃） */
    private Double zoneMin;

    /** 所属温区合规上限（℃） */
    private Double zoneMax;

    /** 是否合规：status=WARN 或温度越界均为 false */
    private Boolean compliant;
}
