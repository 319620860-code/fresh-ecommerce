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

    /** 接入的平台供应商信息：让商家知道走的是哪家平台、接入方式与今日发单量 */
    private PlatformProvider platformProvider;

    /** 平台供应商（mock 达达；换接真实平台时替换 name/code 即可） */
    @Data
    public static class PlatformProvider {
        /** 平台编码：DADA-达达快送 */
        private String code;
        /** 平台名称（商家端展示用） */
        private String name;
        /** 接入方式：模拟接入 / 开放平台 API */
        private String mode;
        /** 平台在线（可发单） */
        private Boolean online;
        /** 今日发单量（PLATFORM 单数，含降级） */
        private Long todayDispatched;
    }
}
