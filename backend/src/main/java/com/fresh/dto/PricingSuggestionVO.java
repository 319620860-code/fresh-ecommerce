package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 智能定价建议（按库存水位 + 临期紧迫度 + 动销热度 自动计算建议折扣）。
 */
@Data
public class PricingSuggestionVO {

    private Long productId;
    private String productName;
    private String productImage;

    /** 当前售价 */
    private BigDecimal price;
    /** 划线价 */
    private BigDecimal originalPrice;
    private Integer stock;

    private LocalDate expiryDate;
    /** 距到期天数（越大越新鲜） */
    private long daysToExpiry;
    /** 近 14 天日均销量 */
    private double avgDaily;
    /** 预计可售天数 */
    private double daysToStockout;

    /** 建议折扣率（1.00 = 不建议调价） */
    private BigDecimal suggestRate;
    /** 建议售价 */
    private BigDecimal suggestPrice;
    /** 建议理由 */
    private String reason;
    /** 紧急度：HIGH / MEDIUM / LOW / NONE */
    private String urgency;

    /** 当前生效折扣率（null = 无折扣） */
    private BigDecimal currentRate;
    /** 当前折后价 */
    private BigDecimal currentDiscountPrice;
}
