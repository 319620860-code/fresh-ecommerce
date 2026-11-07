package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 订单明细 VO。
 */
@Data
public class OrderItemVO {

    private Long id;

    private Long productId;

    /** 规格 id / 名称 / 标重（快照；未选规格为 null） */
    private Long specId;

    private String specName;

    private Integer specWeight;

    private String productName;

    private String productImage;

    private BigDecimal price;

    /** 本行优惠抵扣合计（P3-C3）：会员价 + 临期 + 券分摊 + 秒杀差价，不含积分 */
    private BigDecimal discountAmount;

    /** 主驱动优惠类型（P3-C3）：NONE/MEMBER/COUPON/SECKILL/NEAR_EXPIRY */
    private String promoType;

    /** 来源单据 id（P3-C3）：NEAR_EXPIRY→discount_reminder.id；COUPON→user_coupon.id；
     *  MEMBER/SECKILL 无单据可指，为 NULL */
    private Long promoRefId;

    /** 逐项优惠归属明细（仅订单详情返回，列表页为空） */
    private List<OrderItemPromoVO> promoDetails;

    private Integer quantity;

    /** 小计 */
    private BigDecimal subtotal;

    private String freshnessLevel;

    /** 拣货实重（克）：商家称重录入，用于缺重公示（D2；未称重为 null） */
    private Integer actualWeight;
}
