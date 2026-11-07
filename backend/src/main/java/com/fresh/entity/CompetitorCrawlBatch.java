package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 竞品采集批次（P0-4 只读快照库）。
 *
 * <p>一批次 = 一次实测：记录时间、来源、接口数、自报数、实采数、成功数与空成功数。
 * 差额（reportedTotal - actualCount）非 0、或存在空成功时，批次状态为 DEGRADED，不作为对照基线。</p>
 */
@Data
@TableName("comp_crawl_batch")
public class CompetitorCrawlBatch {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 批次幂等键：同键重复导入直接拒绝 */
    private String batchKey;

    /** QIFRESH/DINGDONG/PUPU/HEMA/SAMS */
    private String competitor;

    /** 实测时间 */
    private LocalDateTime capturedAt;

    /** 数据来源：API/APP/HTML/PROTOCOL */
    private String source;

    /** 证据等级：L1/L1+/L2/L3/L4 */
    private String evidenceLevel;

    /** 本批次探测的接口/用例数 */
    private Integer endpointCount;

    /** 竞品自报总数；无自报口径时为 NULL */
    private Integer reportedTotal;

    /** 实采条数（门店数或 SKU 数或用例数） */
    private Integer actualCount;

    /** 成功条数（已剔除空成功） */
    private Integer successCount;

    /** 空成功：errcode=0 但 data 为空，不计入成功 */
    private Integer emptySuccessCount;

    /** OK-可作对照基线 DEGRADED-差额/空成功异常 */
    private String status;

    /** 状态原因（差额、空成功条数或城市对账不一致） */
    private String statusReason;

    /** 批次备注（样本边界、协议说明等） */
    private String note;

    private LocalDateTime createdAt;
}
