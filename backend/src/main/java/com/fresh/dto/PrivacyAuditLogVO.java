package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 隐私明文查看审计行。
 */
@Data
public class PrivacyAuditLogVO {

    private Long id;
    private String scene;
    private String target;
    private String reason;
    private Long operatorId;
    private String operatorName;
    private LocalDateTime createdAt;
}
