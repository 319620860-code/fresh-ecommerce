package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 预售活动（产地预售：预售价 + 预计发货时间）。
 */
@Data
@TableName("presale_activity")
public class PresaleActivity {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 活动标题 */
    private String title;

    /** 预售商品 product.id */
    private Long productId;

    /** 预售价 */
    private BigDecimal presalePrice;

    /** 预售库存（剩余） */
    private Integer presaleStock;

    /** 每人限购数量 */
    private Integer limitPerUser;

    /** 开始时间 */
    private LocalDateTime startTime;

    /** 结束时间 */
    private LocalDateTime endTime;

    /** 预计发货时间 */
    private LocalDateTime deliveryTime;

    /** 状态：1-启用 0-停用 */
    private Integer status;

    /** 活动来源：solar-term-节气推荐采纳；NULL-商家自建或演示种子 */
    private String source;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
