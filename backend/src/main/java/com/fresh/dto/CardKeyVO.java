package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 卡密单码视图（后台列表用） */
@Data
public class CardKeyVO {
    private Long id;
    private String code;
    private Long batchId;
    private String batchNo;
    private String batchName;
    /** UNUSED / USED / REVOKED / EXPIRED（EXPIRED 为派生态：UNUSED 且已过 expireAt） */
    private String status;
    private String statusText;
    private Long userId;
    private String redeemedBy;
    private LocalDateTime redeemedAt;
    private LocalDateTime expireAt;
    private LocalDateTime createdAt;
}
