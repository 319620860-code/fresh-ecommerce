package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 商家审核列表项（管理端）。
 */
@Data
public class MerchantAuditVO {

    private Long id;

    private Long userId;

    private String username;

    private String shopName;

    private String logo;

    private String description;

    private String contactName;

    private String contactPhone;

    private String address;

    /** 门店业态与坐标状态（S1 门店主数据质量闸门） */
    private String storeFormat;
    private String coordStatus;
    private LocalDateTime dataCheckedAt;

    /** 线下营业时段（到店场景，与线上配送时段独立；为空表示以门店公告为准） */
    private java.time.LocalTime offlineStart;
    private java.time.LocalTime offlineEnd;

    /** 线上配送时段（半小时达营业时段） */
    private java.time.LocalTime businessStart;
    private java.time.LocalTime businessEnd;

    /** 是否具备冷链资质：1-是 0-否 */
    private Integer coldChainCertified;

    /** PENDING-待审核 APPROVED-通过 REJECTED-驳回 */
    private String auditStatus;

    private String auditStatusText;

    private String auditRemark;

    private LocalDateTime createdAt;
}
