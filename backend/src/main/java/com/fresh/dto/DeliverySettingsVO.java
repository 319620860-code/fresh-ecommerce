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

    /** 配送运力渠道：SELF-自有运力(默认) PLATFORM-平台运力(达达模拟) */
    private String deliveryChannel;

    /** 平台运力可用性：演示环境平台在线；离线时订单自动降级自有骑手兜底 */
    private Boolean platformOnline;
}
