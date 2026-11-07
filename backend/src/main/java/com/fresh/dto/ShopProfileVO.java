package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/** 商家店铺资料（商家中心「店铺资料」页） */
@Data
public class ShopProfileVO {
    private String shopName;
    private String description;
    private String logo;
    private String contactName;
    private String contactPhone;
    private String address;
    private BigDecimal latitude;
    private BigDecimal longitude;
    private BigDecimal deliveryRadiusKm;
    private Boolean halfHourEnabled;
    /** 线上配送时段（只读，编辑入口在经营概览的半小时达设置） */
    private java.time.LocalTime businessStart;
    private java.time.LocalTime businessEnd;
    /** 门店业态与线下营业时段（S1 门店主数据） */
    private String storeFormat;
    private java.time.LocalTime offlineStart;
    private java.time.LocalTime offlineEnd;
    /** 坐标状态：OK/SWAPPED/MISSING/OUT_OF_RANGE */
    private String coordStatus;
    private java.time.LocalDateTime dataCheckedAt;
    /** 冷链资质与审核状态由平台维护，商家侧只读 */
    private Boolean coldChainCertified;
    private String auditStatus;
    private String auditRemark;
}
