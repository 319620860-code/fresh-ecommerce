package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 订单组 VO（跨店合单支付的下单响应）。
 * 单店铺时 orders 只有一张子单，orderNo/id 即该子单号（兼容旧前端）。
 */
@Data
public class OrderGroupVO {

    /** 组号（合单支付 out_trade_no；单店铺=该订单号） */
    private String groupNo;

    /** 组内店铺数 */
    private Integer merchantCount;

    /** 首张子单号（单店铺时即唯一子单号），兼容旧前端 */
    private String orderNo;

    /** 首张子单 id（单店铺时即唯一子单 id），兼容旧前端 */
    private Long id;

    private String status;

    private BigDecimal payAmount;

    private BigDecimal totalAmount;

    private BigDecimal freightAmount;

    private BigDecimal couponDiscount;

    private BigDecimal memberDiscount;

    private Integer pointsUsed;

    private BigDecimal pointsDiscount;

    private BigDecimal discountAmount;

    /** 待支付剩余时间（秒） */
    private Long remainSeconds;

    /** 组内子单（按店铺拆分，顺序稳定） */
    private List<OrderVO> orders;
}
