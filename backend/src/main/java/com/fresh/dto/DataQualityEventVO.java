package com.fresh.dto;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 数据质量事件视图：在事件字段基础上补处理人昵称，供管理端列表展示。
 */
@Data
public class DataQualityEventVO {

    private Long id;

    private String domain;

    private String ruleCode;

    private String severity;

    private String bizKey;

    private String detail;

    private String status;

    private Long handledBy;

    /** 处理人昵称/用户名（handledBy 为空时也为空） */
    private String handledByName;

    private LocalDateTime handledAt;

    private LocalDate eventDay;

    private LocalDateTime createdAt;
}
