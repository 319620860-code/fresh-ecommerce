package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 门店主数据质量检查记录：同一门店同一规则只保留最新状态（OPEN/RESOLVED）。
 */
@Data
@TableName("store_data_check")
public class StoreDataCheck {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long merchantId;

    /** COORD_MISSING / COORD_SWAPPED / COORD_OUT_OF_RANGE / HOURS_EMPTY / RADIUS_MISSING */
    private String checkCode;

    /** BLOCK-阻断 WARN-警告 */
    private String severity;

    private String detail;

    /** OPEN-待处理 RESOLVED-已恢复 */
    private String status;

    private LocalDateTime checkedAt;

    private LocalDateTime createdAt;
}
