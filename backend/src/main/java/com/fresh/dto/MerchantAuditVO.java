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

    /** 是否具备冷链资质：1-是 0-否 */
    private Integer coldChainCertified;

    /** PENDING-待审核 APPROVED-通过 REJECTED-驳回 */
    private String auditStatus;

    private String auditStatusText;

    private String auditRemark;

    private LocalDateTime createdAt;
}
