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
    /** 冷链资质与审核状态由平台维护，商家侧只读 */
    private Boolean coldChainCertified;
    private String auditStatus;
    private String auditRemark;
}
