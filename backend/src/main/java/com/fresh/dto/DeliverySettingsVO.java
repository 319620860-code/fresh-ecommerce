package com.fresh.dto;

import lombok.Data;

import java.time.LocalTime;

/**
 * 半小时达设置 VO（商家端配送配置）。
 */
@Data
public class DeliverySettingsVO {

    /** 是否开通半小时达 */
    private Boolean halfHourEnabled;

    /** 营业开始时间 */
    private LocalTime businessStart;

    /** 营业结束时间 */
    private LocalTime businessEnd;
}
