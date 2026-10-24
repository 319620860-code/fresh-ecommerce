package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 商品评价（限已购买用户，每个订单明细限评一次）。
 */
@Data
@TableName("review")
public class Review {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 订单 order.id */
    private Long orderId;

    /** 订单明细 order_item.id */
    private Long orderItemId;

    /** 商品 product.id */
    private Long productId;

    /** 评价用户 user.id */
    private Long userId;

    /** 评分：1-5 星 */
    private Integer rating;

    /** 评价内容 */
    private String content;

    /** 评价图片，逗号分隔 */
    private String images;

    /** 是否匿名：1-是 0-否 */
    private Integer anonymous;

    /** 商家回复 */
    private String reply;

    private LocalDateTime createdAt;
}
