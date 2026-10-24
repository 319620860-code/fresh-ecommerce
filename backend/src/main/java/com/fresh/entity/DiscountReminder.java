package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 临期折扣提醒（生鲜特色）：临期商品自动生成折扣，在有效期内商品列表/详情展示折后价。
 */
@Data
@TableName("discount_reminder")
public class DiscountReminder {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 商品 product.id */
    private Long productId;

    /** 原价 */
    private BigDecimal originalPrice;

    /** 折扣率（如 0.70 表示七折） */
    private BigDecimal discountRate;

    /** 折后价 */
    private BigDecimal discountPrice;

    /** 原因：NEAR_EXPIRY-临期 */
    private String reason;

    /** 生效时间 */
    private LocalDateTime startTime;

    /** 失效时间 */
    private LocalDateTime endTime;

    /** 状态：1-生效 0-失效 */
    private Integer status;

    private LocalDateTime createdAt;
}
