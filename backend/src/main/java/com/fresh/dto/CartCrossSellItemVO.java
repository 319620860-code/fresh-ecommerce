package com.fresh.dto;

import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 搭配购推荐条目：商品字段 + 推荐理由。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class CartCrossSellItemVO extends ProductVO {

    /** 推荐理由：常与「A、B」一起买 / 同类热销 / 大家都在买 */
    private String reason;

    /** 共现次数（兜底推荐为 0） */
    private Integer coCount;

    /** 策略：CO_PURCHASE-共现 HOT_FALLBACK-热销兜底 */
    private String strategy;
}
