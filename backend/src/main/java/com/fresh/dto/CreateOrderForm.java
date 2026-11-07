package com.fresh.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/**
 * 下单请求：
 * - 购物车结算：传 addressId + cartItemIds（为空则结算全部选中商品）
 * - 直接购买（立即购买）：传 addressId + productId + quantity
 */
@Data
public class CreateOrderForm {

    /** 收货地址 ID（必填） */
    @NotNull(message = "请选择收货地址")
    private Long addressId;

    /** 购物车条目 ID 列表（购物车结算） */
    private List<Long> cartItemIds;

    /** 商品 ID（直接购买） */
    private Long productId;

    /** 规格 ID（直接购买可选；为空走商品默认价） */
    private Long specId;

    /** 数量（直接购买） */
    @Min(value = 1, message = "购买数量不能小于 1")
    private Integer quantity;

    /** 订单备注 */
    @Size(max = 200, message = "备注不能超过 200 字")
    private String remark;

    /** 期望配送日期（可选，默认尽快送达） */
    private LocalDate deliveryDate;

    /** 期望配送时段（可选，如 09:00-11:00） */
    private String deliverySlot;

    /** 使用的优惠券 user_coupon.id（单券，兼容旧前端） */
    private Long couponId;

    /** 使用的多张优惠券 id（多券叠加，优先于 couponId） */
    private List<Long> couponIds;

    /** 是否使用积分抵扣（可选，默认否） */
    private Boolean usePoints;
}
