package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 竞品批次视图（P0-4）：在实体字段之外补差额、状态原因与实际快照条数。
 */
@Data
public class CompetitorBatchVO {

    private Long id;

    private String batchKey;

    private String competitor;

    private LocalDateTime capturedAt;

    private String source;

    private String evidenceLevel;

    private Integer endpointCount;

    private Integer reportedTotal;

    private Integer actualCount;

    /** reportedTotal - actualCount；无自报口径时为 NULL */
    private Integer diff;

    private Integer successCount;

    /** 空成功：errcode=0 但 data 为空，不计入成功 */
    private Integer emptySuccessCount;

    /** OK / DEGRADED */
    private String status;

    private String statusReason;

    private String note;

    private Integer storeCount;

    private Integer skuCount;

    private LocalDateTime createdAt;
}
