package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 卡密批次视图（含核销统计） */
@Data
public class CardKeyBatchVO {
    private Long id;
    private String batchNo;
    private String name;
    private String benefitType;
    /** 权益中文描述，前端直接展示，不再自行拼接 */
    private String benefitText;
    private Long memberLevelId;
    private String memberLevelName;
    private Integer durationDays;
    private Integer points;
    private Long couponTemplateId;
    private String couponName;
    private String codePrefix;
    private Integer quantity;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private String remark;
    private Integer status;
    private LocalDateTime createdAt;
    private Long total;
    private Long used;
    private Long revoked;
    private Long unused;
    private Long expired;
}
