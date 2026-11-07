package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 数据质量事件（P1-D2）：5 条规则的统一落点。
 *
 * <p>同一 ruleCode + bizKey + 自然日只保留一条事件，由唯一键 {@code uk_rule_biz_day} 保证幂等。</p>
 */
@Data
@TableName("data_quality_event")
public class DataQualityEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** STORE/PRODUCT/ORDER/PRICE/STOCK/DELIVERY/COMPETITOR */
    private String domain;

    /** COORD_SWAPPED/HOURS_EMPTY/RADIUS_MISSING/PRICE_BELOW_COST/SECKILL_STOCK_DIFF */
    private String ruleCode;

    /** BLOCK/WARN/INFO */
    private String severity;

    /** merchant:12 / product:345 / seckill:7 */
    private String bizKey;

    private String detail;

    /** OPEN/HANDLED/IGNORED */
    private String status;

    /** 处理人 user.id */
    private Long handledBy;

    private LocalDateTime handledAt;

    /** 事件归属日（幂等键组成部分） */
    private LocalDate eventDay;

    private LocalDateTime createdAt;
}
