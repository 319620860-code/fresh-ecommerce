package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 订单明细 VO。
 */
@Data
public class OrderItemVO {

    private Long id;

    private Long productId;

    private String productName;

    private String productImage;

    private BigDecimal price;

    private Integer quantity;

    /** 小计 */
    private BigDecimal subtotal;

    private String freshnessLevel;

    /** 拣货实重（克）：商家称重录入，用于缺重公示（D2；未称重为 null） */
    private Integer actualWeight;
}
