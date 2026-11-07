package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单行逐项优惠归属明细（P3-C3）。
 * 一行商品可能同时命中临期折扣、会员价、优惠券、秒杀活动价，逐项各记一条，
 * 用于售后对账、毛利复盘与临期折扣效果归因。
 */
@Data
@TableName("order_item_promo")
public class OrderItemPromo {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 订单 order.id */
    private Long orderId;

    /** 订单行 order_item.id */
    private Long orderItemId;

    /** 优惠类型：MEMBER/COUPON/SECKILL/NEAR_EXPIRY */
    private String promoType;

    /** 来源单据 id：NEAR_EXPIRY→discount_reminder.id，COUPON→user_coupon.id；
     *  MEMBER/SECKILL 无单据可指，为 NULL（不为此扩展 PromotionResult / OrderLine 入参） */
    private Long promoRefId;

    /** 该类型在本行的抵扣金额 */
    private BigDecimal discountAmount;

    /** 同一行内的展示顺序 */
    private Integer sortNo;

    private LocalDateTime createdAt;

    /** 计算期临时下标（对应下单行顺序），落库前回填 order_item_id 后清空，不持久化 */
    @TableField(exist = false)
    private Integer itemIndex;
}
