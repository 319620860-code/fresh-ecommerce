package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商品改价历史（P0-3 商家端「改价历史」抽屉）。
 */
@Data
public class PriceLogVO {

    private Long id;

    private Long productId;

    private BigDecimal oldPrice;

    private BigDecimal newPrice;

    private BigDecimal oldOriginalPrice;

    private BigDecimal newOriginalPrice;

    /** 来源码：MANUAL/DYNAMIC_PRICING/SECKILL/BATCH_IMPORT */
    private String source;

    /** 来源中文说明（前端直接展示） */
    private String sourceLabel;

    /** 来源业务单 id（如 discount_reminder.id） */
    private Long refId;

    private Long operatorId;

    /** 操作人昵称（缺失时回退用户名） */
    private String operatorName;

    /**
     * 毛利告警码（仅平台管理端改价历史回算）：MARGIN_BELOW_FLOOR；
     * 无告警或成本价缺失时为 null。
     */
    private String warningCode;

    /** 告警说明（与 warningCode 成对返回，前端可直接展示） */
    private String warningMessage;

    private LocalDateTime createdAt;
}
