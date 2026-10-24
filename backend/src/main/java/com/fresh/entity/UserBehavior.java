package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户行为埋点（个性化推荐数据底座）。
 */
@Data
@TableName("user_behavior")
public class UserBehavior {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 用户 user.id */
    private Long userId;

    /** 商品 product.id */
    private Long productId;

    /** 行为类型：VIEW-浏览 CLICK-点击 CART-加购 ORDER-下单 EXPOSE-曝光 */
    private String behaviorType;

    /** 来源页面：home/list/detail/search/cart */
    private String source;

    private LocalDateTime createdAt;
}
